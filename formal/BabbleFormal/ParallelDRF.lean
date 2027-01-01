/-
  BabbleFormal.ParallelDRF
  End-to-end Operational Data-Race Freedom (DRF), Heap-Frame Preservation, Scoped-Borrow
  Memory Preservation, Deep-Uniqueness Necessity, and Arbitrary-Tree Associative Reduction
  Determinism for BIP043 structured parallelism over BIP053's 2×3 capability grid.

  Connects `Capability.lean`, `Effect.lean`, and `ModalKind.lean` to a concrete pointer-bearing
  object heap (`Heap`), static expression type/capability/@THREADSAFE checker (`synthCap`,
  `ValidParallelFork`), and big-step operational semantics (`EvalParExpr`) with mutable fields,
  multi-hop paths, branch-local fresh allocations, `syncAtomic` concurrent primitives, and
  BIP028 exception throwing/catching.
-/
import BabbleFormal.Capability
import BabbleFormal.Effect
import BabbleFormal.ModalKind

namespace BabbleFormal

-- ============================================================================
-- 1. Concrete Pointer-Bearing Object Heap & Multi-Hop Reachability
-- ============================================================================

abbrev Loc := Nat
abbrev FieldIdx := Nat
abbrev VarId := Nat

/-- Runtime synchronization discipline of a heap object. -/
inductive LocKind where
  | unsync      -- Plain Babble object, array, or mutable collection
  | syncAtomic  -- Synchronized concurrent object (`class send sync`)
  deriving DecidableEq, Repr

/-- Runtime values stored in variables and object fields. -/
inductive Val where
  | scalar (n : Int)
  | ref (l : Loc)
  | nullVal
  deriving DecidableEq, Repr

/-- Concrete heap object with synchronization kind and mutable field slots. -/
structure HeapObj where
  kind   : LocKind
  fields : FieldIdx → Val

abbrev Heap := Loc → Option HeapObj

def heapKind (h : Heap) (l : Loc) : LocKind :=
  match h l with
  | some o => o.kind
  | none   => .unsync

def heapWriteField (h : Heap) (l : Loc) (f : FieldIdx) (v : Val) : Heap :=
  fun l' =>
    if l' = l then
      (h l).map (fun o => { o with fields := fun f' => if f' = f then v else o.fields f' })
    else
      h l'

def heapAllocScalarObj (h : Heap) (l : Loc) (initScalar : Int) : Heap :=
  fun l' =>
    if l' = l then
      some { kind := .unsync, fields := fun _ => .scalar initScalar }
    else
      h l'

/-- Multi-hop unsynchronized pointer reachability in `h`: traverses arbitrarily many object
    field edges (including cyclic object graphs), stopping at `syncAtomic` boundaries. -/
inductive Reachable (h : Heap) : Loc → Loc → Prop where
  | refl (l : Loc) : Reachable h l l
  | step {l1 l2 l3 : Loc} {o : HeapObj} (f : FieldIdx) :
      h l1 = some o →
      o.kind = .unsync →
      o.fields f = .ref l2 →
      Reachable h l2 l3 →
      Reachable h l1 l3

theorem Reachable.trans {h : Heap} {a b c : Loc}
    (hab : Reachable h a b) (hbc : Reachable h b c) : Reachable h a c := by
  induction hab with
  | refl _ => exact hbc
  | step f hl hk hf _ ih => exact Reachable.step f hl hk hf (ih hbc)

theorem Reachable.step_right {h : Heap} {a b c : Loc} {o : HeapObj} (f : FieldIdx)
    (hab : Reachable h a b) (hb : h b = some o) (hk : o.kind = .unsync) (hf : o.fields f = .ref c) :
    Reachable h a c :=
  hab.trans (Reachable.step f hb hk hf (Reachable.refl c))

/-- Dynamic memory footprint recorded during operational execution. -/
structure Footprint where
  reads  : Loc → Prop
  writes : Loc → Prop

def Footprint.empty : Footprint :=
  { reads := fun _ => False, writes := fun _ => False }

def Footprint.union (a b : Footprint) : Footprint :=
  { reads  := fun l => a.reads l ∨ b.reads l
    writes := fun l => a.writes l ∨ b.writes l }

def Footprint.readLoc (l : Loc) : Footprint :=
  { reads := fun l' => l' = l, writes := fun _ => False }

def Footprint.writeLoc (l : Loc) : Footprint :=
  { reads := fun _ => False, writes := fun l' => l' = l }

/-- A data race exists between two concurrent executions iff there is an unsynchronized
    heap location accessed by both where at least one writes it. -/
def HasDataRace (kind : Loc → LocKind) (f1 f2 : Footprint) : Prop :=
  ∃ l : Loc,
    kind l = .unsync ∧
    ((f1.writes l ∧ (f2.reads l ∨ f2.writes l)) ∨
     (f2.writes l ∧ (f1.reads l ∨ f1.writes l)))

def RegionDisjoint (r1 r2 : Loc → Prop) : Prop :=
  ∀ l, ¬ (r1 l ∧ r2 l)

-- ============================================================================
-- 2. Expression Syntax, Static Capability/@THREADSAFE Checker, & Operational Semantics
-- ============================================================================

/-- Core expression language for parallel branches (`BIP043` + `BIP053` + `BIP028`). -/
inductive ParExpr where
  | lit (n : Int)
  | readVar (x : VarId)
  | readPath (base : ParExpr) (path : List FieldIdx)
  | writeField (base : ParExpr) (targetField : FieldIdx) (rhs : ParExpr)
  | atomicWrite (base : ParExpr) (targetField : FieldIdx) (rhs : ParExpr)
  | callPure (fnEff : EffectSummary) (arg : ParExpr)
  | allocLocal (initScalar : Int) (y : VarId) (body : ParExpr)
  | seq (e1 e2 : ParExpr)
  | ifZero (cond thenBr elseBr : ParExpr)
  | throwEx (payload : ParExpr)
  | tryCatch (body : ParExpr) (errVar : VarId) (handler : ParExpr)

abbrev CapEnv := VarId → Option Capability

def extendCapEnv (γ : CapEnv) (x : VarId) (c : Capability) : CapEnv :=
  fun y => if y = x then some c else γ y

/-- Stored-field capability schema (`Capability.resolve_stored_only_shared`: every stored heap
    field capability satisfies `isStoredCap = true`, i.e., `constShared` or `mutShared`). -/
structure FieldSchema where
  capOf      : FieldIdx → Capability
  all_stored : ∀ f, (capOf f).isStoredCap = true

/-- Purely static capability & `@THREADSAFE` checker for branch expressions:
    synthesizes `some c` iff `e` is well-typed with capability `c` and `@THREADSAFE`.
    Directly uses `Capability.adaptPath`, `Capability.implicitTransfer`, `Capability.join`,
    and `EffectSummary.threadsafe` — with ZERO mention of heaps or footprints. -/
def synthCap (S : FieldSchema) (γ : CapEnv) : ParExpr → Option Capability
  | .lit _ => some .constShared
  | .readVar x => γ x
  | .readPath base path =>
      match synthCap S γ base with
      | none => none
      | some baseCap => Capability.adaptPath baseCap (path.map S.capOf)
  | .writeField base tf rhs =>
      match synthCap S γ base, synthCap S γ rhs with
      | some baseCap, some rhsCap =>
          let fCap := S.capOf tf
          if baseCap.isMut && fCap.isMut && (Capability.implicitTransfer rhsCap fCap).isSome then
            some .constShared
          else
            none
      | _, _ => none
  | .atomicWrite base tf rhs =>
      match synthCap S γ base, synthCap S γ rhs with
      | some _, some rhsCap =>
          if S.capOf tf == .constShared
             && (Capability.implicitTransfer rhsCap .constShared).isSome then
            some .constShared
          else
            none
      | _, _ => none
  | .callPure fnEff arg =>
      match synthCap S γ arg with
      | some argCap =>
          if fnEff.threadsafe then some argCap else none
      | none => none
  | .allocLocal _ y body =>
      synthCap S (extendCapEnv γ y .mutUnique) body
  | .seq e1 e2 =>
      match synthCap S γ e1 with
      | some _ => synthCap S γ e2
      | none   => none
  | .ifZero cond tBr fBr =>
      match synthCap S γ cond, synthCap S γ tBr, synthCap S γ fBr with
      | some _, some ct, some cf => some (Capability.join ct cf)
      | _, _, _ => none
  | .throwEx payload =>
      match synthCap S γ payload with
      | some pCap =>
          if (Capability.implicitTransfer pCap .constShared).isSome then
            some .constShared
          else
            none
      | none => none
  | .tryCatch body errVar handler =>
      match synthCap S γ body, synthCap S (extendCapEnv γ errVar .constShared) handler with
      | some cb, some ch => some (Capability.join cb ch)
      | _, _ => none

abbrev ValEnv := VarId → Option Val

def extendValEnv (ρ : ValEnv) (x : VarId) (v : Val) : ValEnv :=
  fun y => if y = x then some v else ρ y

inductive Outcome where
  | ok  (v : Val)
  | exn (v : Val)
  deriving DecidableEq, Repr

/-- Multi-hop operational path dereference (`v.f₁.f₂...fₖ`), recording every dereferenced
    object address in `fp.reads`. -/
inductive EvalPath (h : Heap) : Val → List FieldIdx → Val → Footprint → Prop where
  | nil (v : Val) :
      EvalPath h v [] v Footprint.empty
  | cons {l : Loc} {o : HeapObj} {f : FieldIdx} {rest : List FieldIdx}
      {vOut : Val} {fpRest : Footprint} :
      h l = some o →
      EvalPath h (o.fields f) rest vOut fpRest →
      EvalPath h (.ref l) (f :: rest) vOut (Footprint.union (Footprint.readLoc l) fpRest)

/-- Big-step operational semantics of `ParExpr` with concrete heap mutation, branch-private
    fresh allocation arena `arena`, and `BIP028` exception unwinding. -/
inductive EvalParExpr (arena : Loc → Prop) :
    Heap → ValEnv → ParExpr → Heap → Outcome → Footprint → Prop where
  | lit (h : Heap) (ρ : ValEnv) (n : Int) :
      EvalParExpr arena h ρ (.lit n) h (.ok (.scalar n)) Footprint.empty
  | readVar {h : Heap} {ρ : ValEnv} {x : VarId} {v : Val}
      (hx : ρ x = some v) :
      EvalParExpr arena h ρ (.readVar x) h (.ok v) Footprint.empty
  | readPathOk {h h1 : Heap} {ρ : ValEnv} {base : ParExpr} {path : List FieldIdx}
      {vBase vOut : Val} {fp1 fpPath : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.ok vBase) fp1)
      (hpath : EvalPath h1 vBase path vOut fpPath) :
      EvalParExpr arena h ρ (.readPath base path) h1 (.ok vOut) (Footprint.union fp1 fpPath)
  | readPathExn {h h1 : Heap} {ρ : ValEnv} {base : ParExpr} {path : List FieldIdx}
      {ev : Val} {fp1 : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.exn ev) fp1) :
      EvalParExpr arena h ρ (.readPath base path) h1 (.exn ev) fp1
  | writeFieldOk {h h1 h2 : Heap} {ρ : ValEnv} {base rhs : ParExpr} {tf : FieldIdx}
      {l : Loc} {o : HeapObj} {vRhs : Val} {fp1 fp2 : Footprint}
      (hbase   : EvalParExpr arena h ρ base h1 (.ok (.ref l)) fp1)
      (hrhs    : EvalParExpr arena h1 ρ rhs h2 (.ok vRhs) fp2)
      (hobj    : h2 l = some o)
      (hunsync : o.kind = .unsync) :
      EvalParExpr arena h ρ (.writeField base tf rhs)
        (heapWriteField h2 l tf vRhs) (.ok (.scalar 0))
        (Footprint.union (Footprint.union fp1 fp2) (Footprint.writeLoc l))
  | writeFieldBaseExn {h h1 : Heap} {ρ : ValEnv} {base rhs : ParExpr} {tf : FieldIdx}
      {ev : Val} {fp1 : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.exn ev) fp1) :
      EvalParExpr arena h ρ (.writeField base tf rhs) h1 (.exn ev) fp1
  | writeFieldRhsExn {h h1 h2 : Heap} {ρ : ValEnv} {base rhs : ParExpr} {tf : FieldIdx}
      {vBase ev : Val} {fp1 fp2 : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.ok vBase) fp1)
      (hrhs  : EvalParExpr arena h1 ρ rhs h2 (.exn ev) fp2) :
      EvalParExpr arena h ρ (.writeField base tf rhs) h2 (.exn ev) (Footprint.union fp1 fp2)
  | atomicWriteOk {h h1 h2 : Heap} {ρ : ValEnv} {base rhs : ParExpr} {tf : FieldIdx}
      {l : Loc} {o : HeapObj} {vRhs : Val} {fp1 fp2 : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.ok (.ref l)) fp1)
      (hrhs  : EvalParExpr arena h1 ρ rhs h2 (.ok vRhs) fp2)
      (hobj  : h2 l = some o)
      (hsync : o.kind = .syncAtomic) :
      EvalParExpr arena h ρ (.atomicWrite base tf rhs)
        (heapWriteField h2 l tf vRhs) (.ok (.scalar 0))
        (Footprint.union (Footprint.union fp1 fp2) (Footprint.writeLoc l))
  | atomicWriteBaseExn {h h1 : Heap} {ρ : ValEnv} {base rhs : ParExpr} {tf : FieldIdx}
      {ev : Val} {fp1 : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.exn ev) fp1) :
      EvalParExpr arena h ρ (.atomicWrite base tf rhs) h1 (.exn ev) fp1
  | atomicWriteRhsExn {h h1 h2 : Heap} {ρ : ValEnv} {base rhs : ParExpr} {tf : FieldIdx}
      {vBase ev : Val} {fp1 fp2 : Footprint}
      (hbase : EvalParExpr arena h ρ base h1 (.ok vBase) fp1)
      (hrhs  : EvalParExpr arena h1 ρ rhs h2 (.exn ev) fp2) :
      EvalParExpr arena h ρ (.atomicWrite base tf rhs) h2 (.exn ev) (Footprint.union fp1 fp2)
  | callPureStep {h h1 : Heap} {ρ : ValEnv} {eff : EffectSummary} {arg : ParExpr}
      {out : Outcome} {fp : Footprint}
      (harg : EvalParExpr arena h ρ arg h1 out fp) :
      EvalParExpr arena h ρ (.callPure eff arg) h1 out fp
  | allocLocalStep {h h2 : Heap} {ρ : ValEnv} {initScalar : Int} {y : VarId} {body : ParExpr}
      {lFresh : Loc} {out : Outcome} {fp : Footprint}
      (hfresh : h lFresh = none)
      (harena : arena lFresh)
      (hbody  : EvalParExpr arena (heapAllocScalarObj h lFresh initScalar)
                  (extendValEnv ρ y (.ref lFresh)) body h2 out fp) :
      EvalParExpr arena h ρ (.allocLocal initScalar y body) h2 out
        (Footprint.union (Footprint.writeLoc lFresh) fp)
  | seqOk {h h1 h2 : Heap} {ρ : ValEnv} {e1 e2 : ParExpr} {v1 : Val}
      {out2 : Outcome} {fp1 fp2 : Footprint}
      (h1ev : EvalParExpr arena h ρ e1 h1 (.ok v1) fp1)
      (h2ev : EvalParExpr arena h1 ρ e2 h2 out2 fp2) :
      EvalParExpr arena h ρ (.seq e1 e2) h2 out2 (Footprint.union fp1 fp2)
  | seqExn {h h1 : Heap} {ρ : ValEnv} {e1 e2 : ParExpr} {ev : Val} {fp1 : Footprint}
      (h1ev : EvalParExpr arena h ρ e1 h1 (.exn ev) fp1) :
      EvalParExpr arena h ρ (.seq e1 e2) h1 (.exn ev) fp1
  | ifTrue {h h1 h2 : Heap} {ρ : ValEnv} {cond tBr fBr : ParExpr}
      {out : Outcome} {fp1 fp2 : Footprint}
      (hc : EvalParExpr arena h ρ cond h1 (.ok (.scalar 0)) fp1)
      (ht : EvalParExpr arena h1 ρ tBr h2 out fp2) :
      EvalParExpr arena h ρ (.ifZero cond tBr fBr) h2 out (Footprint.union fp1 fp2)
  | ifFalse {h h1 h2 : Heap} {ρ : ValEnv} {cond tBr fBr : ParExpr} {n : Int}
      {out : Outcome} {fp1 fp2 : Footprint}
      (hne : n ≠ 0)
      (hc : EvalParExpr arena h ρ cond h1 (.ok (.scalar n)) fp1)
      (hf : EvalParExpr arena h1 ρ fBr h2 out fp2) :
      EvalParExpr arena h ρ (.ifZero cond tBr fBr) h2 out (Footprint.union fp1 fp2)
  | ifCondExn {h h1 : Heap} {ρ : ValEnv} {cond tBr fBr : ParExpr} {ev : Val} {fp1 : Footprint}
      (hc : EvalParExpr arena h ρ cond h1 (.exn ev) fp1) :
      EvalParExpr arena h ρ (.ifZero cond tBr fBr) h1 (.exn ev) fp1
  | throwOk {h h1 : Heap} {ρ : ValEnv} {payload : ParExpr} {v : Val} {fp : Footprint}
      (hp : EvalParExpr arena h ρ payload h1 (.ok v) fp) :
      EvalParExpr arena h ρ (.throwEx payload) h1 (.exn v) fp
  | throwExn {h h1 : Heap} {ρ : ValEnv} {payload : ParExpr} {ev : Val} {fp : Footprint}
      (hp : EvalParExpr arena h ρ payload h1 (.exn ev) fp) :
      EvalParExpr arena h ρ (.throwEx payload) h1 (.exn ev) fp
  | tryOk {h h1 : Heap} {ρ : ValEnv} {body handler : ParExpr} {errVar : VarId}
      {v : Val} {fp : Footprint}
      (hb : EvalParExpr arena h ρ body h1 (.ok v) fp) :
      EvalParExpr arena h ρ (.tryCatch body errVar handler) h1 (.ok v) fp
  | tryCatchExn {h h1 h2 : Heap} {ρ : ValEnv} {body handler : ParExpr}
      {errVar : VarId} {ev : Val} {out2 : Outcome} {fp1 fp2 : Footprint}
      (hb : EvalParExpr arena h ρ body h1 (.exn ev) fp1)
      (hh : EvalParExpr arena h1 (extendValEnv ρ errVar ev) handler h2 out2 fp2) :
      EvalParExpr arena h ρ (.tryCatch body errVar handler) h2 out2
        (Footprint.union fp1 fp2)

/-- Operational evaluation never alters the synchronization kind (`heapKind`) of any location:
    pre-existing `unsync` and `syncAtomic` objects keep their `LocKind`, and freshly allocated
    arena objects have `LocKind.unsync` (matching `heapKind h lFresh = .unsync` on `h lFresh = none`). -/
theorem evalParExpr_preserves_heapKind {arena : Loc → Prop}
    {h h' : Heap} {ρ : ValEnv} {e : ParExpr} {out : Outcome} {fp : Footprint}
    (hev : EvalParExpr arena h ρ e h' out fp) :
    ∀ l : Loc, heapKind h' l = heapKind h l := by
  induction hev with
  | lit _ _ _ | readVar _ => intro _; rfl
  | readPathOk _ _ ih | readPathExn _ ih | writeFieldBaseExn _ ih
  | atomicWriteBaseExn _ ih | callPureStep _ ih | seqExn _ ih
  | ifCondExn _ ih | throwOk _ ih | throwExn _ ih | tryOk _ ih =>
    exact ih
  | writeFieldRhsExn _ _ ih1 ih2 | atomicWriteRhsExn _ _ ih1 ih2
  | seqOk _ _ ih1 ih2 | ifTrue _ _ ih1 ih2 | ifFalse _ _ _ ih1 ih2
  | tryCatchExn _ _ ih1 ih2 =>
    intro l; rw [ih2 l, ih1 l]
  | @writeFieldOk _ _ h2 _ _ _ tf lw o vRhs _ _ _ _ hobj _ ih1 ih2
  | @atomicWriteOk _ _ h2 _ _ _ tf lw o vRhs _ _ _ _ hobj _ ih1 ih2 =>
    intro l
    have hstep : heapKind (heapWriteField h2 lw tf vRhs) l = heapKind h2 l := by
      unfold heapKind heapWriteField
      by_cases hll : l = lw
      · subst hll; simp [hobj]
      · simp [hll]
    rw [hstep, ih2 l, ih1 l]
  | @allocLocalStep h _ _ initScalar _ _ lFresh _ _ hfresh _ _ ih =>
    intro l
    rw [ih l]
    unfold heapKind heapAllocScalarObj
    by_cases hll : l = lFresh
    · subst hll; simp [hfresh]
    · simp [hll]

-- ============================================================================
-- 3. Inductive Heap Capability Invariant & Operational Framing Preservation
-- ============================================================================

structure BranchHeapState (S : FieldSchema) (arena readPool mutPool immPool : Loc → Prop)
    (h0 h : Heap) : Prop where
  arena_sub_mut      : ∀ l, arena l → mutPool l
  mut_sub_read       : ∀ l, mutPool l → readPool l
  imm_sub_read       : ∀ l, immPool l → readPool l
  imm_mut_disjoint   : RegionDisjoint immPool mutPool
  no_dangling        : ∀ l1 o1 f l2, h l1 = some o1 → o1.fields f = .ref l2 → ∃ o2, h l2 = some o2
  sync_kind_same     : ∀ l o, h l = some o → o.kind = .syncAtomic → heapKind h0 l = .syncAtomic
  outside_unmodified : ∀ l, ¬ mutPool l → heapKind h0 l = .unsync → h l = h0 l
  read_closed : ∀ l1 l2 o1 o2 f,
      readPool l1 → h l1 = some o1 → o1.kind = .unsync →
      o1.fields f = .ref l2 → h l2 = some o2 → o2.kind = .unsync →
      readPool l2
  mut_closed : ∀ l1 l2 o1 o2 f,
      mutPool l1 → h l1 = some o1 → o1.kind = .unsync →
      (S.capOf f).isMut = true →
      o1.fields f = .ref l2 → h l2 = some o2 → o2.kind = .unsync →
      mutPool l2
  const_field_imm : ∀ l1 l2 o1 o2 f,
      readPool l1 → h l1 = some o1 → o1.kind = .unsync →
      S.capOf f = .constShared →
      o1.fields f = .ref l2 → h l2 = some o2 → o2.kind = .unsync →
      immPool l2
  imm_closed : ∀ l1 l2 o1 o2 f,
      immPool l1 → h l1 = some o1 → o1.kind = .unsync →
      o1.fields f = .ref l2 → h l2 = some o2 → o2.kind = .unsync →
      immPool l2
  sync_field_const_imm : ∀ l1 o1 f,
      h l1 = some o1 → o1.kind = .syncAtomic →
      ∀ l2 o2, o1.fields f = .ref l2 → h l2 = some o2 → o2.kind = .unsync →
      S.capOf f = .constShared ∧ immPool l2

def ValValid (readPool mutPool immPool : Loc → Prop) (h : Heap) (v : Val) (c : Capability) : Prop :=
  match v with
  | .scalar _ | .nullVal => True
  | .ref l =>
      ∃ o, h l = some o ∧
        (o.kind = .unsync →
          readPool l
          ∧ (c.isMut = true → mutPool l)
          ∧ (c.guaranteesDeepImmutability = true → immPool l))

def OutcomeValid (readPool mutPool immPool : Loc → Prop) (h : Heap)
    (out : Outcome) (c : Capability) : Prop :=
  match out with
  | .ok v  => ValValid readPool mutPool immPool h v c
  | .exn v => ValValid readPool mutPool immPool h v .constShared

def EnvValid (readPool mutPool immPool : Loc → Prop) (h : Heap) (γ : CapEnv) (ρ : ValEnv) : Prop :=
  ∀ x c, γ x = some c → ∃ v, ρ x = some v ∧ ValValid readPool mutPool immPool h v c

structure FramedFootprint (h0 : Heap) (readPool mutPool : Loc → Prop) (fp : Footprint) : Prop where
  reads_ok  : ∀ l, fp.reads l  → heapKind h0 l = .unsync → readPool l
  writes_ok : ∀ l, fp.writes l → heapKind h0 l = .unsync → mutPool l

private theorem framed_empty (h0 : Heap) (readPool mutPool : Loc → Prop) :
    FramedFootprint h0 readPool mutPool Footprint.empty :=
  ⟨fun _ h => False.elim h, fun _ h => False.elim h⟩

private theorem framed_union {h0 : Heap} {readPool mutPool : Loc → Prop} {f1 f2 : Footprint}
    (h1 : FramedFootprint h0 readPool mutPool f1)
    (h2 : FramedFootprint h0 readPool mutPool f2) :
    FramedFootprint h0 readPool mutPool (Footprint.union f1 f2) where
  reads_ok := fun l hl hu => by
    cases hl with
    | inl ha => exact h1.reads_ok l ha hu
    | inr hb => exact h2.reads_ok l hb hu
  writes_ok := fun l hl hu => by
    cases hl with
    | inl ha => exact h1.writes_ok l ha hu
    | inr hb => exact h2.writes_ok l hb hu

theorem valValid_implicitTransfer {readPool mutPool immPool : Loc → Prop} {h : Heap}
    {v : Val} {s t : Capability}
    (hv : ValValid readPool mutPool immPool h v s)
    (htr : (Capability.implicitTransfer s t).isSome = true) :
    ValValid readPool mutPool immPool h v t := by
  cases v with
  | scalar _ | nullVal => trivial
  | ref l =>
    rcases hv with ⟨o, hl, hprop⟩
    refine ⟨o, hl, fun huns => ?_⟩
    rcases hprop huns with ⟨hr, hm, hi⟩
    have hmut_imp : t.isMut = true → s.isMut = true := by
      revert htr; cases s <;> cases t <;> decide
    have himm_imp : t.guaranteesDeepImmutability = true → s.guaranteesDeepImmutability = true := by
      revert htr; cases s <;> cases t <;> decide
    exact ⟨hr, fun htm => hm (hmut_imp htm), fun hti => hi (himm_imp hti)⟩

private theorem outcomeValid_join_left {readPool mutPool immPool : Loc → Prop} {h : Heap}
    {out : Outcome} {c1 c2 : Capability}
    (ho : OutcomeValid readPool mutPool immPool h out c1) :
    OutcomeValid readPool mutPool immPool h out (Capability.join c1 c2) := by
  cases out with
  | ok v  => exact valValid_implicitTransfer ho (Capability.join_upper_left c1 c2)
  | exn _ => exact ho

private theorem outcomeValid_join_right {readPool mutPool immPool : Loc → Prop} {h : Heap}
    {out : Outcome} {c1 c2 : Capability}
    (ho : OutcomeValid readPool mutPool immPool h out c2) :
    OutcomeValid readPool mutPool immPool h out (Capability.join c1 c2) := by
  cases out with
  | ok v  => exact valValid_implicitTransfer ho (Capability.join_upper_right c1 c2)
  | exn _ => exact ho

private theorem valValid_preserve_heap {readPool mutPool immPool : Loc → Prop} {h1 h2 : Heap}
    (hdom : ∀ l o1, h1 l = some o1 → ∃ o2, h2 l = some o2 ∧ o2.kind = o1.kind)
    {v : Val} {c : Capability}
    (hv : ValValid readPool mutPool immPool h1 v c) :
    ValValid readPool mutPool immPool h2 v c := by
  cases v with
  | scalar _ | nullVal => trivial
  | ref l =>
    rcases hv with ⟨o1, hl1, hp1⟩
    rcases hdom l o1 hl1 with ⟨o2, hl2, hkeq⟩
    exact ⟨o2, hl2, fun hk2 => hp1 (hkeq ▸ hk2)⟩

private theorem envValid_preserve_heap {readPool mutPool immPool : Loc → Prop} {h1 h2 : Heap}
    (hdom : ∀ l o1, h1 l = some o1 → ∃ o2, h2 l = some o2 ∧ o2.kind = o1.kind)
    {γ : CapEnv} {ρ : ValEnv}
    (henv : EnvValid readPool mutPool immPool h1 γ ρ) :
    EnvValid readPool mutPool immPool h2 γ ρ := by
  intro x c hγ
  rcases henv x c hγ with ⟨v, hρ, hv⟩
  exact ⟨v, hρ, valValid_preserve_heap hdom hv⟩

private theorem envValid_extend {readPool mutPool immPool : Loc → Prop} {h : Heap}
    {γ : CapEnv} {ρ : ValEnv} {x : VarId} {c : Capability} {v : Val}
    (henv : EnvValid readPool mutPool immPool h γ ρ)
    (hv : ValValid readPool mutPool immPool h v c) :
    EnvValid readPool mutPool immPool h (extendCapEnv γ x c) (extendValEnv ρ x v) := by
  intro y cy hy
  unfold extendCapEnv at hy
  unfold extendValEnv
  by_cases hyx : y = x
  · subst hyx
    simp only [↓reduceIte, Option.some.injEq] at hy ⊢
    subst hy
    exact ⟨v, rfl, hv⟩
  · simp only [hyx, ↓reduceIte] at hy ⊢
    exact henv y cy hy

private theorem heapWriteField_dom {h : Heap} {l : Loc} {f : FieldIdx} {v : Val} :
    ∀ l0 o1, h l0 = some o1 → ∃ o2, heapWriteField h l f v l0 = some o2 ∧ o2.kind = o1.kind := by
  intro l0 o1 hl0
  unfold heapWriteField
  by_cases hll : l0 = l
  · subst hll; simp [hl0]
  · simp [hll, hl0]

private theorem heapWriteField_inv_dom {h : Heap} {l : Loc} {f : FieldIdx} {v : Val} :
    ∀ l0 o2, heapWriteField h l f v l0 = some o2 → ∃ o1, h l0 = some o1 ∧ o1.kind = o2.kind := by
  intro l0 o2 hl0
  unfold heapWriteField at hl0
  by_cases hll : l0 = l
  · subst hll
    cases hh : h l0 with
    | none => simp [hh] at hl0
    | some o1 =>
      simp only [↓reduceIte, hh, Option.map_some, Option.some.injEq] at hl0
      exact ⟨o1, rfl, by rw [← hl0]⟩
  · simp only [hll, ↓reduceIte] at hl0
    exact ⟨o2, hl0, rfl⟩

private theorem heapAllocScalarObj_dom {h : Heap} {lFresh : Loc} (hfresh : h lFresh = none)
    (initScalar : Int) :
    ∀ l0 o1, h l0 = some o1 →
      ∃ o2, heapAllocScalarObj h lFresh initScalar l0 = some o2 ∧ o2.kind = o1.kind := by
  intro l0 o1 hl0
  have hne : l0 ≠ lFresh := by
    intro heq; subst heq; rw [hfresh] at hl0; nomatch hl0
  unfold heapAllocScalarObj
  simp [hne, hl0]

private theorem dom_trans {h1 h2 h3 : Heap}
    (h12 : ∀ l0 o0, h1 l0 = some o0 → ∃ o1, h2 l0 = some o1 ∧ o1.kind = o0.kind)
    (h23 : ∀ l0 o1, h2 l0 = some o1 → ∃ o2, h3 l0 = some o2 ∧ o2.kind = o1.kind) :
    ∀ l0 o0, h1 l0 = some o0 → ∃ o2, h3 l0 = some o2 ∧ o2.kind = o0.kind := by
  intro l0 o0 hl0
  rcases h12 l0 o0 hl0 with ⟨o1, hl1, hk1⟩
  rcases h23 l0 o1 hl1 with ⟨o2, hl2, hk2⟩
  exact ⟨o2, hl2, hk2.trans hk1⟩

/-- Multi-hop `EvalPath` + `Capability.adaptPath` preserves `ValValid` across arbitrary-depth
    pointer chains and frames every intermediate read into `readPool`. -/
theorem evalPath_frame_sound {S : FieldSchema} {arena readPool mutPool immPool : Loc → Prop}
    {h0 h : Heap} (hbhs : BranchHeapState S arena readPool mutPool immPool h0 h) :
    ∀ {path : List FieldIdx} {vBase vOut : Val} {cBase cOut : Capability} {fp : Footprint},
      EvalPath h vBase path vOut fp →
      ValValid readPool mutPool immPool h vBase cBase →
      Capability.adaptPath cBase (path.map S.capOf) = some cOut →
      ValValid readPool mutPool immPool h vOut cOut
      ∧ FramedFootprint h0 readPool mutPool fp := by
  intro path
  induction path with
  | nil =>
    intro vBase vOut cBase cOut fp hep hv hadapt
    cases hep with
    | nil _ =>
      simp only [List.map_nil, Capability.adaptPath, Option.some.injEq] at hadapt
      subst hadapt
      exact ⟨hv, framed_empty h0 readPool mutPool⟩
  | cons f rest ih =>
    intro vBase vOut cBase cOut fp hep hv hadapt
    cases hep with
    | @cons l o _ _ _ fpRest hl hrest =>
      simp only [List.map_cons, Capability.adaptPath] at hadapt
      cases hstepCap : Capability.adapt cBase (S.capOf f) with
      | none => simp [hstepCap] at hadapt
      | some cNext =>
        simp only [hstepCap] at hadapt
        have hstep_ok :
            FramedFootprint h0 readPool mutPool (Footprint.readLoc l)
            ∧ ValValid readPool mutPool immPool h (o.fields f) cNext := by
          cases hkind : o.kind with
          | unsync =>
            rcases hv with ⟨o', hl', hprop⟩
            rw [hl] at hl'; injection hl' with hoeq; subst hoeq
            rcases hprop hkind with ⟨hr_l, hm_l, hi_l⟩
            have hfr : FramedFootprint h0 readPool mutPool (Footprint.readLoc l) :=
              ⟨fun l' heq _ => by subst heq; exact hr_l,
               fun _ hf => False.elim hf⟩
            refine ⟨hfr, ?_⟩
            cases hfv : o.fields f with
            | scalar _ | nullVal => trivial
            | ref l2 =>
              rcases hbhs.no_dangling l o f l2 hl hfv with ⟨o2, hl2⟩
              refine ⟨o2, hl2, fun hk2 => ?_⟩
              have hr2 : readPool l2 := hbhs.read_closed l l2 o o2 f hr_l hl hkind hfv hl2 hk2
              have hst := S.all_stored f
              refine ⟨hr2, ?_, ?_⟩
              · intro hcNextMut
                have hcBaseAndField : cBase.isMut = true ∧ (S.capOf f).isMut = true := by
                  revert hst hstepCap hcNextMut
                  cases cBase <;> cases (S.capOf f) <;> cases cNext <;> decide
                exact hbhs.mut_closed l l2 o o2 f (hm_l hcBaseAndField.1) hl hkind
                  hcBaseAndField.2 hfv hl2 hk2
              · intro hcNextImm
                have hcases : S.capOf f = .constShared ∨ cBase.guaranteesDeepImmutability = true := by
                  revert hst hstepCap hcNextImm
                  cases cBase <;> cases (S.capOf f) <;> cases cNext <;> decide
                cases hcases with
                | inl hfconst =>
                  exact hbhs.const_field_imm l l2 o o2 f hr_l hl hkind hfconst hfv hl2 hk2
                | inr hbimm =>
                  exact hbhs.imm_closed l l2 o o2 f (hi_l hbimm) hl hkind hfv hl2 hk2
          | syncAtomic =>
            have hk0 : heapKind h0 l = .syncAtomic := hbhs.sync_kind_same l o hl hkind
            have hfr : FramedFootprint h0 readPool mutPool (Footprint.readLoc l) :=
              ⟨fun l' heq huns0 => by subst heq; rw [hk0] at huns0; exact LocKind.noConfusion huns0,
               fun _ hf => False.elim hf⟩
            refine ⟨hfr, ?_⟩
            cases hfv : o.fields f with
            | scalar _ | nullVal => trivial
            | ref l2 =>
              rcases hbhs.no_dangling l o f l2 hl hfv with ⟨o2, hl2⟩
              refine ⟨o2, hl2, fun hk2 => ?_⟩
              rcases hbhs.sync_field_const_imm l o f hl hkind l2 o2 hfv hl2 hk2 with ⟨hfconst, himm2⟩
              rw [hfconst] at hstepCap
              simp only [Capability.adapt, Option.some.injEq] at hstepCap
              subst hstepCap
              exact ⟨hbhs.imm_sub_read l2 himm2,
                     fun hm => Bool.noConfusion hm,
                     fun _ => himm2⟩
        rcases ih hrest hstep_ok.2 hadapt with ⟨hvOut, hfrRest⟩
        exact ⟨hvOut, framed_union hstep_ok.1 hfrRest⟩

private theorem branchHeapState_write_unsync
    {S : FieldSchema} {arena readPool mutPool immPool : Loc → Prop}
    {h0 h : Heap} (hbhs : BranchHeapState S arena readPool mutPool immPool h0 h)
    {l : Loc} {o : HeapObj} {tf : FieldIdx} {vRhs : Val}
    (hl : h l = some o) (huns : o.kind = .unsync) (hmut_l : mutPool l)
    (hfmut : (S.capOf tf).isMut = true)
    (hvrhs : ValValid readPool mutPool immPool h vRhs (S.capOf tf)) :
    BranchHeapState S arena readPool mutPool immPool h0 (heapWriteField h l tf vRhs) where
  arena_sub_mut := hbhs.arena_sub_mut
  mut_sub_read  := hbhs.mut_sub_read
  imm_sub_read  := hbhs.imm_sub_read
  imm_mut_disjoint := hbhs.imm_mut_disjoint
  no_dangling := fun l1 o1 f l2 hl1 hfv => by
    unfold heapWriteField at hl1
    by_cases h1 : l1 = l
    · subst h1
      simp only [↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv
      by_cases h2 : f = tf
      · subst h2; simp only [↓reduceIte] at hfv
        rw [hfv] at hvrhs
        rcases hvrhs with ⟨o2, hl2, _⟩
        rcases heapWriteField_dom l2 o2 hl2 with ⟨o2', hl2', _⟩
        exact ⟨o2', hl2'⟩
      · simp only [h2, ↓reduceIte] at hfv
        rcases hbhs.no_dangling l1 o f l2 hl hfv with ⟨o2, hl2⟩
        rcases heapWriteField_dom l2 o2 hl2 with ⟨o2', hl2', _⟩
        exact ⟨o2', hl2'⟩
    · simp only [h1, ↓reduceIte] at hl1
      rcases hbhs.no_dangling l1 o1 f l2 hl1 hfv with ⟨o2, hl2⟩
      rcases heapWriteField_dom l2 o2 hl2 with ⟨o2', hl2', _⟩
      exact ⟨o2', hl2'⟩
  sync_kind_same := fun l1 o1 hl1 hk1 => by
    rcases heapWriteField_inv_dom l1 o1 hl1 with ⟨o0, h0l, hkeq⟩
    exact hbhs.sync_kind_same l1 o0 h0l (hkeq.trans hk1)
  outside_unmodified := fun l1 hnotmut huns0 => by
    have hne : l1 ≠ l := fun heq => hnotmut (heq ▸ hmut_l)
    unfold heapWriteField
    simp [hne, hbhs.outside_unmodified l1 hnotmut huns0]
  read_closed := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2 => by
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    have hk2_old : o2_old.kind = .unsync := hk2_eq.trans hk2
    unfold heapWriteField at hl1
    by_cases h1 : l1 = l
    · subst h1
      simp only [↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv
      by_cases h2 : f = tf
      · subst h2; simp only [↓reduceIte] at hfv
        rw [hfv] at hvrhs
        rcases hvrhs with ⟨o2', hl2', hp2⟩
        rw [hl2_old] at hl2'; injection hl2' with heq; subst heq
        exact (hp2 hk2_old).1
      · simp only [h2, ↓reduceIte] at hfv
        exact hbhs.read_closed l1 l2 o o2_old f hr1 hl huns hfv hl2_old hk2_old
    · simp only [h1, ↓reduceIte] at hl1
      exact hbhs.read_closed l1 l2 o1 o2_old f hr1 hl1 hk1 hfv hl2_old hk2_old
  mut_closed := fun l1 l2 o1 o2 f hm1 hl1 hk1 hfm hfv hl2 hk2 => by
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    have hk2_old : o2_old.kind = .unsync := hk2_eq.trans hk2
    unfold heapWriteField at hl1
    by_cases h1 : l1 = l
    · subst h1
      simp only [↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv
      by_cases h2 : f = tf
      · subst h2; simp only [↓reduceIte] at hfv
        rw [hfv] at hvrhs
        rcases hvrhs with ⟨o2', hl2', hp2⟩
        rw [hl2_old] at hl2'; injection hl2' with heq; subst heq
        exact (hp2 hk2_old).2.1 hfmut
      · simp only [h2, ↓reduceIte] at hfv
        exact hbhs.mut_closed l1 l2 o o2_old f hm1 hl huns hfm hfv hl2_old hk2_old
    · simp only [h1, ↓reduceIte] at hl1
      exact hbhs.mut_closed l1 l2 o1 o2_old f hm1 hl1 hk1 hfm hfv hl2_old hk2_old
  const_field_imm := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfc hfv hl2 hk2 => by
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    have hk2_old : o2_old.kind = .unsync := hk2_eq.trans hk2
    unfold heapWriteField at hl1
    by_cases h1 : l1 = l
    · subst h1
      simp only [↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv
      have hne_f : f ≠ tf := by
        intro heq; subst heq; rw [hfc] at hfmut; exact Bool.noConfusion hfmut
      simp only [hne_f, ↓reduceIte] at hfv
      exact hbhs.const_field_imm l1 l2 o o2_old f hr1 hl huns hfc hfv hl2_old hk2_old
    · simp only [h1, ↓reduceIte] at hl1
      exact hbhs.const_field_imm l1 l2 o1 o2_old f hr1 hl1 hk1 hfc hfv hl2_old hk2_old
  imm_closed := fun l1 l2 o1 o2 f hi1 hl1 hk1 hfv hl2 hk2 => by
    have hne : l1 ≠ l := fun heq => hbhs.imm_mut_disjoint l ⟨heq ▸ hi1, hmut_l⟩
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    unfold heapWriteField at hl1
    simp only [hne, ↓reduceIte] at hl1
    exact hbhs.imm_closed l1 l2 o1 o2_old f hi1 hl1 hk1 hfv hl2_old (hk2_eq.trans hk2)
  sync_field_const_imm := fun l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2 => by
    have hne : l1 ≠ l := by
      intro heq; subst heq
      simp only [heapWriteField, ↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; rw [huns] at hk1; exact LocKind.noConfusion hk1
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    unfold heapWriteField at hl1
    simp only [hne, ↓reduceIte] at hl1
    exact hbhs.sync_field_const_imm l1 o1 f hl1 hk1 l2 o2_old hfv hl2_old (hk2_eq.trans hk2)

private theorem branchHeapState_write_sync
    {S : FieldSchema} {arena readPool mutPool immPool : Loc → Prop}
    {h0 h : Heap} (hbhs : BranchHeapState S arena readPool mutPool immPool h0 h)
    {l : Loc} {o : HeapObj} {tf : FieldIdx} {vRhs : Val}
    (hl : h l = some o) (hsync : o.kind = .syncAtomic)
    (hfconst : S.capOf tf = .constShared)
    (hvrhs : ValValid readPool mutPool immPool h vRhs .constShared) :
    BranchHeapState S arena readPool mutPool immPool h0 (heapWriteField h l tf vRhs) where
  arena_sub_mut := hbhs.arena_sub_mut
  mut_sub_read  := hbhs.mut_sub_read
  imm_sub_read  := hbhs.imm_sub_read
  imm_mut_disjoint := hbhs.imm_mut_disjoint
  no_dangling := fun l1 o1 f l2 hl1 hfv => by
    unfold heapWriteField at hl1
    by_cases h1 : l1 = l
    · subst h1
      simp only [↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv
      by_cases h2 : f = tf
      · subst h2; simp only [↓reduceIte] at hfv
        rw [hfv] at hvrhs
        rcases hvrhs with ⟨o2, hl2, _⟩
        rcases heapWriteField_dom l2 o2 hl2 with ⟨o2', hl2', _⟩
        exact ⟨o2', hl2'⟩
      · simp only [h2, ↓reduceIte] at hfv
        rcases hbhs.no_dangling l1 o f l2 hl hfv with ⟨o2, hl2⟩
        rcases heapWriteField_dom l2 o2 hl2 with ⟨o2', hl2', _⟩
        exact ⟨o2', hl2'⟩
    · simp only [h1, ↓reduceIte] at hl1
      rcases hbhs.no_dangling l1 o1 f l2 hl1 hfv with ⟨o2, hl2⟩
      rcases heapWriteField_dom l2 o2 hl2 with ⟨o2', hl2', _⟩
      exact ⟨o2', hl2'⟩
  sync_kind_same := fun l1 o1 hl1 hk1 => by
    rcases heapWriteField_inv_dom l1 o1 hl1 with ⟨o0, h0l, hkeq⟩
    exact hbhs.sync_kind_same l1 o0 h0l (hkeq.trans hk1)
  outside_unmodified := fun l1 hnotmut huns0 => by
    have hk0 : heapKind h0 l = .syncAtomic := hbhs.sync_kind_same l o hl hsync
    have hne : l1 ≠ l := by
      intro heq; subst heq; rw [hk0] at huns0; exact LocKind.noConfusion huns0
    unfold heapWriteField
    simp [hne, hbhs.outside_unmodified l1 hnotmut huns0]
  read_closed := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2 => by
    have hne : l1 ≠ l := by
      intro heq; subst heq
      simp only [heapWriteField, ↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; rw [hsync] at hk1; exact LocKind.noConfusion hk1
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    unfold heapWriteField at hl1; simp only [hne, ↓reduceIte] at hl1
    exact hbhs.read_closed l1 l2 o1 o2_old f hr1 hl1 hk1 hfv hl2_old (hk2_eq.trans hk2)
  mut_closed := fun l1 l2 o1 o2 f hm1 hl1 hk1 hfm hfv hl2 hk2 => by
    have hne : l1 ≠ l := by
      intro heq; subst heq
      simp only [heapWriteField, ↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; rw [hsync] at hk1; exact LocKind.noConfusion hk1
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    unfold heapWriteField at hl1; simp only [hne, ↓reduceIte] at hl1
    exact hbhs.mut_closed l1 l2 o1 o2_old f hm1 hl1 hk1 hfm hfv hl2_old (hk2_eq.trans hk2)
  const_field_imm := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfc hfv hl2 hk2 => by
    have hne : l1 ≠ l := by
      intro heq; subst heq
      simp only [heapWriteField, ↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; rw [hsync] at hk1; exact LocKind.noConfusion hk1
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    unfold heapWriteField at hl1; simp only [hne, ↓reduceIte] at hl1
    exact hbhs.const_field_imm l1 l2 o1 o2_old f hr1 hl1 hk1 hfc hfv hl2_old (hk2_eq.trans hk2)
  imm_closed := fun l1 l2 o1 o2 f hi1 hl1 hk1 hfv hl2 hk2 => by
    have hne : l1 ≠ l := by
      intro heq; subst heq
      simp only [heapWriteField, ↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; rw [hsync] at hk1; exact LocKind.noConfusion hk1
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    unfold heapWriteField at hl1; simp only [hne, ↓reduceIte] at hl1
    exact hbhs.imm_closed l1 l2 o1 o2_old f hi1 hl1 hk1 hfv hl2_old (hk2_eq.trans hk2)
  sync_field_const_imm := fun l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2 => by
    rcases heapWriteField_inv_dom l2 o2 hl2 with ⟨o2_old, hl2_old, hk2_eq⟩
    have hk2_old : o2_old.kind = .unsync := hk2_eq.trans hk2
    unfold heapWriteField at hl1
    by_cases h1 : l1 = l
    · subst h1
      simp only [↓reduceIte, hl, Option.map_some, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv
      by_cases h2 : f = tf
      · subst h2; simp only [↓reduceIte] at hfv
        rw [hfv] at hvrhs
        rcases hvrhs with ⟨o2', hl2', hp2⟩
        rw [hl2_old] at hl2'; injection hl2' with heq; subst heq
        exact ⟨hfconst, (hp2 hk2_old).2.2 rfl⟩
      · simp only [h2, ↓reduceIte] at hfv
        exact hbhs.sync_field_const_imm l1 o f hl hsync l2 o2_old hfv hl2_old hk2_old
    · simp only [h1, ↓reduceIte] at hl1
      exact hbhs.sync_field_const_imm l1 o1 f hl1 hk1 l2 o2_old hfv hl2_old hk2_old

private theorem branchHeapState_allocLocal
    {S : FieldSchema} {arena readPool mutPool immPool : Loc → Prop}
    {h0 h : Heap} (hbhs : BranchHeapState S arena readPool mutPool immPool h0 h)
    {lFresh : Loc} (hfresh : h lFresh = none) (harena : arena lFresh) (initScalar : Int) :
    BranchHeapState S arena readPool mutPool immPool h0 (heapAllocScalarObj h lFresh initScalar) where
  arena_sub_mut := hbhs.arena_sub_mut
  mut_sub_read  := hbhs.mut_sub_read
  imm_sub_read  := hbhs.imm_sub_read
  imm_mut_disjoint := hbhs.imm_mut_disjoint
  no_dangling := fun l1 o1 f l2 hl1 hfv => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv; nomatch hfv
    · simp only [h1, ↓reduceIte] at hl1
      rcases hbhs.no_dangling l1 o1 f l2 hl1 hfv with ⟨o2, hl2⟩
      rcases heapAllocScalarObj_dom hfresh initScalar l2 o2 hl2 with ⟨o2', hl2', _⟩
      exact ⟨o2', hl2'⟩
  sync_kind_same := fun l1 o1 hl1 hk1 => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; exact LocKind.noConfusion hk1
    · simp only [h1, ↓reduceIte] at hl1
      exact hbhs.sync_kind_same l1 o1 hl1 hk1
  outside_unmodified := fun l1 hnotmut huns0 => by
    have hmut_f : mutPool lFresh := hbhs.arena_sub_mut lFresh harena
    have hne : l1 ≠ lFresh := fun heq => hnotmut (heq ▸ hmut_f)
    unfold heapAllocScalarObj
    simp [hne, hbhs.outside_unmodified l1 hnotmut huns0]
  read_closed := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2 => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv; nomatch hfv
    · simp only [h1, ↓reduceIte] at hl1
      unfold heapAllocScalarObj at hl2
      by_cases h2 : l2 = lFresh
      · subst h2
        exact hbhs.mut_sub_read l2 (hbhs.arena_sub_mut l2 harena)
      · simp only [h2, ↓reduceIte] at hl2
        exact hbhs.read_closed l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2
  mut_closed := fun l1 l2 o1 o2 f hm1 hl1 hk1 hfm hfv hl2 hk2 => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv; nomatch hfv
    · simp only [h1, ↓reduceIte] at hl1
      unfold heapAllocScalarObj at hl2
      by_cases h2 : l2 = lFresh
      · subst h2; exact hbhs.arena_sub_mut l2 harena
      · simp only [h2, ↓reduceIte] at hl2
        exact hbhs.mut_closed l1 l2 o1 o2 f hm1 hl1 hk1 hfm hfv hl2 hk2
  const_field_imm := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfc hfv hl2 hk2 => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv; nomatch hfv
    · simp only [h1, ↓reduceIte] at hl1
      rcases hbhs.no_dangling l1 o1 f l2 hl1 hfv with ⟨o2_old, hl2_old⟩
      have hne2 : l2 ≠ lFresh := by
        intro heq; subst heq; rw [hfresh] at hl2_old; nomatch hl2_old
      unfold heapAllocScalarObj at hl2; simp only [hne2, ↓reduceIte] at hl2
      exact hbhs.const_field_imm l1 l2 o1 o2 f hr1 hl1 hk1 hfc hfv hl2 hk2
  imm_closed := fun l1 l2 o1 o2 f hi1 hl1 hk1 hfv hl2 hk2 => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hfv; nomatch hfv
    · simp only [h1, ↓reduceIte] at hl1
      rcases hbhs.no_dangling l1 o1 f l2 hl1 hfv with ⟨o2_old, hl2_old⟩
      have hne2 : l2 ≠ lFresh := by
        intro heq; subst heq; rw [hfresh] at hl2_old; nomatch hl2_old
      unfold heapAllocScalarObj at hl2; simp only [hne2, ↓reduceIte] at hl2
      exact hbhs.imm_closed l1 l2 o1 o2 f hi1 hl1 hk1 hfv hl2 hk2
  sync_field_const_imm := fun l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2 => by
    unfold heapAllocScalarObj at hl1
    by_cases h1 : l1 = lFresh
    · subst h1; simp only [↓reduceIte, Option.some.injEq] at hl1
      subst hl1; dsimp at hk1; exact LocKind.noConfusion hk1
    · simp only [h1, ↓reduceIte] at hl1
      rcases hbhs.no_dangling l1 o1 f l2 hl1 hfv with ⟨o2_old, hl2_old⟩
      have hne2 : l2 ≠ lFresh := by
        intro heq; subst heq; rw [hfresh] at hl2_old; nomatch hl2_old
      unfold heapAllocScalarObj at hl2; simp only [hne2, ↓reduceIte] at hl2
      exact hbhs.sync_field_const_imm l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2

/-- Core Operational Preservation & Heap-Framing Theorem:
    Any expression `e` accepted by `synthCap S γ e = some c` and evaluated operationally via
    `EvalParExpr arena h ρ e h' out fp`:
      1. Preserves `BranchHeapState` on `h'` (leaving all outside unsync addresses untouched),
      2. Preserves domain & `LocKind` of all pre-existing objects,
      3. Produces a valid normal or exceptional `OutcomeValid` in `h'`, and
      4. Confines every unsynchronized read in `fp` to `readPool` and every unsynchronized
         write in `fp` to `mutPool` (`FramedFootprint h0 readPool mutPool fp`). -/
theorem evalParExpr_frame_sound
    {S : FieldSchema} {arena readPool mutPool immPool : Loc → Prop}
    {h0 h h' : Heap} {ρ : ValEnv} {e : ParExpr} {out : Outcome} {fp : Footprint}
    (hev : EvalParExpr arena h ρ e h' out fp) :
    ∀ {γ : CapEnv} {c : Capability},
      BranchHeapState S arena readPool mutPool immPool h0 h →
      EnvValid readPool mutPool immPool h γ ρ →
      synthCap S γ e = some c →
      BranchHeapState S arena readPool mutPool immPool h0 h'
      ∧ (∀ l0 o1, h l0 = some o1 → ∃ o2, h' l0 = some o2 ∧ o2.kind = o1.kind)
      ∧ OutcomeValid readPool mutPool immPool h' out c
      ∧ FramedFootprint h0 readPool mutPool fp := by
  induction hev with
  | lit h ρ n =>
    intro γ c hbhs _ hsyn
    simp only [synthCap, Option.some.injEq] at hsyn; subst hsyn
    exact ⟨hbhs, fun l0 o1 hl0 => ⟨o1, hl0, rfl⟩, trivial, framed_empty h0 readPool mutPool⟩

  | readVar hx =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    rcases henv _ c hsyn with ⟨v', hx', hv⟩
    rw [hx] at hx'; injection hx' with heq; subst heq
    exact ⟨hbhs, fun l0 o1 hl0 => ⟨o1, hl0, rfl⟩, hv, framed_empty h0 readPool mutPool⟩

  | @readPathOk _ _ _ base _ _ _ _ _ hbase hpath ih =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      simp only [hbc] at hsyn
      rcases ih hbhs henv hbc with ⟨hbhs1, hdom1, hvBase, hfr1⟩
      rcases evalPath_frame_sound hbhs1 hpath hvBase hsyn with ⟨hvOut, hfrPath⟩
      exact ⟨hbhs1, hdom1, hvOut, framed_union hfr1 hfrPath⟩

  | @readPathExn _ _ _ base _ _ _ hbase ih =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      rcases ih hbhs henv hbc with ⟨hbhs1, hdom1, hexn, hfr1⟩
      exact ⟨hbhs1, hdom1, hexn, hfr1⟩

  | @writeFieldOk h h1 h2 ρ base rhs tf l o vRhs fp1 fp2 hbase hrhs hobj hunsync ihBase ihRhs =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      cases hrc : synthCap S γ rhs with
      | none => simp [hbc, hrc] at hsyn
      | some rhsCap =>
        simp only [hbc, hrc] at hsyn
        cases hcond : (baseCap.isMut && (S.capOf tf).isMut
                       && (Capability.implicitTransfer rhsCap (S.capOf tf)).isSome) with
        | false => simp [hcond] at hsyn
        | true =>
          simp only [hcond, ↓reduceIte, Option.some.injEq] at hsyn; subst hsyn
          simp only [Bool.and_eq_true] at hcond
          rcases hcond with ⟨⟨hbm, hfm⟩, htr⟩
          rcases ihBase hbhs henv hbc with ⟨hbhs1, hdom1, hvBase1, hfr1⟩
          have henv1 := envValid_preserve_heap hdom1 henv
          rcases ihRhs hbhs1 henv1 hrc with ⟨hbhs2, hdom2, hvRhs2, hfr2⟩
          dsimp only [OutcomeValid] at hvBase1 hvRhs2
          have hvBase2 := valValid_preserve_heap hdom2 hvBase1
          rcases hvBase2 with ⟨o', hl', hpropL⟩
          rw [hobj] at hl'; injection hl' with hoeq; subst hoeq
          have hmut_l : mutPool l := (hpropL hunsync).2.1 hbm
          have hvRhsSlot := valValid_implicitTransfer hvRhs2 htr
          have hbhs3 := branchHeapState_write_unsync hbhs2 hobj hunsync hmut_l hfm hvRhsSlot
          have hfrW : FramedFootprint h0 readPool mutPool (Footprint.writeLoc l) :=
            ⟨fun _ hf => False.elim hf,
             fun l' heq _ => by subst heq; exact hmut_l⟩
          exact ⟨hbhs3, dom_trans (dom_trans hdom1 hdom2) heapWriteField_dom, trivial,
                 framed_union (framed_union hfr1 hfr2) hfrW⟩

  | @writeFieldBaseExn _ _ _ base _ _ _ _ hbase ih =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      rcases ih hbhs henv hbc with ⟨hbhs1, hdom1, hexn, hfr1⟩
      exact ⟨hbhs1, hdom1, hexn, hfr1⟩

  | @writeFieldRhsExn _ _ _ _ base rhs _ _ _ _ _ hbase hrhs ihBase ihRhs =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      cases hrc : synthCap S γ rhs with
      | none => simp [hbc, hrc] at hsyn
      | some rhsCap =>
        rcases ihBase hbhs henv hbc with ⟨hbhs1, hdom1, _, hfr1⟩
        rcases ihRhs hbhs1 (envValid_preserve_heap hdom1 henv) hrc with ⟨hbhs2, hdom2, hexn, hfr2⟩
        exact ⟨hbhs2, dom_trans hdom1 hdom2, hexn, framed_union hfr1 hfr2⟩

  | @atomicWriteOk h h1 h2 ρ base rhs tf l o vRhs fp1 fp2 hbase hrhs hobj hsync ihBase ihRhs =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      cases hrc : synthCap S γ rhs with
      | none => simp [hbc, hrc] at hsyn
      | some rhsCap =>
        simp only [hbc, hrc] at hsyn
        cases hcond : ((S.capOf tf == .constShared)
                       && (Capability.implicitTransfer rhsCap .constShared).isSome) with
        | false => simp [hcond] at hsyn
        | true =>
          simp only [hcond, ↓reduceIte, Option.some.injEq] at hsyn; subst hsyn
          simp only [Bool.and_eq_true, beq_iff_eq] at hcond
          rcases hcond with ⟨hfconst, htr⟩
          rcases ihBase hbhs henv hbc with ⟨hbhs1, hdom1, _, hfr1⟩
          rcases ihRhs hbhs1 (envValid_preserve_heap hdom1 henv) hrc with ⟨hbhs2, hdom2, hvRhs2, hfr2⟩
          dsimp only [OutcomeValid] at hvRhs2
          have hvRhsConst := valValid_implicitTransfer hvRhs2 htr
          have hbhs3 := branchHeapState_write_sync hbhs2 hobj hsync hfconst hvRhsConst
          have hk0 : heapKind h0 l = .syncAtomic := hbhs2.sync_kind_same l o hobj hsync
          have hfrW : FramedFootprint h0 readPool mutPool (Footprint.writeLoc l) :=
            ⟨fun _ hf => False.elim hf,
             fun l' heq huns0 => by subst heq; rw [hk0] at huns0; exact LocKind.noConfusion huns0⟩
          exact ⟨hbhs3, dom_trans (dom_trans hdom1 hdom2) heapWriteField_dom, trivial,
                 framed_union (framed_union hfr1 hfr2) hfrW⟩

  | @atomicWriteBaseExn _ _ _ base _ _ _ _ hbase ih =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      rcases ih hbhs henv hbc with ⟨hbhs1, hdom1, hexn, hfr1⟩
      exact ⟨hbhs1, hdom1, hexn, hfr1⟩

  | @atomicWriteRhsExn _ _ _ _ base rhs _ _ _ _ _ hbase hrhs ihBase ihRhs =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hbc : synthCap S γ base with
    | none => simp [hbc] at hsyn
    | some baseCap =>
      cases hrc : synthCap S γ rhs with
      | none => simp [hbc, hrc] at hsyn
      | some rhsCap =>
        rcases ihBase hbhs henv hbc with ⟨hbhs1, hdom1, _, hfr1⟩
        rcases ihRhs hbhs1 (envValid_preserve_heap hdom1 henv) hrc with ⟨hbhs2, hdom2, hexn, hfr2⟩
        exact ⟨hbhs2, dom_trans hdom1 hdom2, hexn, framed_union hfr1 hfr2⟩

  | @callPureStep h h1 ρ eff arg out fp harg ih =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hac : synthCap S γ arg with
    | none => simp [hac] at hsyn
    | some argCap =>
      simp only [hac] at hsyn
      cases hts : eff.threadsafe with
      | false => simp [hts] at hsyn
      | true =>
        simp only [hts, ↓reduceIte, Option.some.injEq] at hsyn; subst hsyn
        exact ih hbhs henv hac

  | @allocLocalStep h h2 ρ initScalar y body lFresh out fp hfresh harena hbody ih =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    have hbhs1 := branchHeapState_allocLocal hbhs hfresh harena initScalar
    have hdomA := heapAllocScalarObj_dom hfresh initScalar
    have henvA := envValid_preserve_heap hdomA henv
    have hmut_f : mutPool lFresh := hbhs.arena_sub_mut lFresh harena
    have hvFresh : ValValid readPool mutPool immPool
        (heapAllocScalarObj h lFresh initScalar) (.ref lFresh) .mutUnique := by
      refine ⟨{ kind := .unsync, fields := fun _ => .scalar initScalar }, ?_, ?_⟩
      · unfold heapAllocScalarObj; simp
      · intro _
        exact ⟨hbhs.mut_sub_read lFresh hmut_f, fun _ => hmut_f, fun hd => Bool.noConfusion hd⟩
    rcases ih hbhs1 (envValid_extend (x := y) henvA hvFresh) hsyn with ⟨hbhs2, hdom2, hout, hfrBody⟩
    have hfrAlloc : FramedFootprint h0 readPool mutPool (Footprint.writeLoc lFresh) :=
      ⟨fun _ hf => False.elim hf,
       fun l' heq _ => by subst heq; exact hmut_f⟩
    exact ⟨hbhs2, dom_trans hdomA hdom2, hout, framed_union hfrAlloc hfrBody⟩

  | @seqOk _ _ _ _ e1 _ _ _ _ _ h1ev h2ev ih1 ih2 =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hc1 : synthCap S γ e1 with
    | none => simp [hc1] at hsyn
    | some c1 =>
      simp only [hc1] at hsyn
      rcases ih1 hbhs henv hc1 with ⟨hbhs1, hdom1, _, hfr1⟩
      rcases ih2 hbhs1 (envValid_preserve_heap hdom1 henv) hsyn with ⟨hbhs2, hdom2, hout2, hfr2⟩
      exact ⟨hbhs2, dom_trans hdom1 hdom2, hout2, framed_union hfr1 hfr2⟩

  | @seqExn _ _ _ e1 _ _ _ h1ev ih1 =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hc1 : synthCap S γ e1 with
    | none => simp [hc1] at hsyn
    | some c1 =>
      rcases ih1 hbhs henv hc1 with ⟨hbhs1, hdom1, hexn, hfr1⟩
      exact ⟨hbhs1, hdom1, hexn, hfr1⟩

  | @ifTrue _ _ _ _ cond tBr fBr _ _ _ hc ht ihc iht =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcc : synthCap S γ cond with
    | none => simp [hcc] at hsyn
    | some cc =>
      cases hct : synthCap S γ tBr with
      | none => simp [hcc, hct] at hsyn
      | some ct =>
        cases hcf : synthCap S γ fBr with
        | none => simp [hcc, hct, hcf] at hsyn
        | some cf =>
          simp only [hcc, hct, hcf, Option.some.injEq] at hsyn; subst hsyn
          rcases ihc hbhs henv hcc with ⟨hbhs1, hdom1, _, hfr1⟩
          rcases iht hbhs1 (envValid_preserve_heap hdom1 henv) hct with ⟨hbhs2, hdom2, hout2, hfr2⟩
          exact ⟨hbhs2, dom_trans hdom1 hdom2, outcomeValid_join_left hout2, framed_union hfr1 hfr2⟩

  | @ifFalse _ _ _ _ cond tBr fBr _ _ _ _ _ hc hf ihc ihf =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcc : synthCap S γ cond with
    | none => simp [hcc] at hsyn
    | some cc =>
      cases hct : synthCap S γ tBr with
      | none => simp [hcc, hct] at hsyn
      | some ct =>
        cases hcf : synthCap S γ fBr with
        | none => simp [hcc, hct, hcf] at hsyn
        | some cf =>
          simp only [hcc, hct, hcf, Option.some.injEq] at hsyn; subst hsyn
          rcases ihc hbhs henv hcc with ⟨hbhs1, hdom1, _, hfr1⟩
          rcases ihf hbhs1 (envValid_preserve_heap hdom1 henv) hcf with ⟨hbhs2, hdom2, hout2, hfr2⟩
          exact ⟨hbhs2, dom_trans hdom1 hdom2, outcomeValid_join_right hout2, framed_union hfr1 hfr2⟩

  | @ifCondExn _ _ _ cond _ _ _ _ hc ihc =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcc : synthCap S γ cond with
    | none => simp [hcc] at hsyn
    | some cc =>
      rcases ihc hbhs henv hcc with ⟨hbhs1, hdom1, hexn, hfr1⟩
      exact ⟨hbhs1, hdom1, hexn, hfr1⟩

  | @throwOk _ _ _ payload _ _ hp ihp =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcp : synthCap S γ payload with
    | none => simp [hcp] at hsyn
    | some pCap =>
      simp only [hcp] at hsyn
      cases htr : (Capability.implicitTransfer pCap .constShared).isSome with
      | false => simp [htr] at hsyn
      | true =>
        rcases ihp hbhs henv hcp with ⟨hbhs1, hdom1, hvp, hfr⟩
        dsimp only [OutcomeValid] at hvp
        exact ⟨hbhs1, hdom1, valValid_implicitTransfer hvp htr, hfr⟩

  | @throwExn _ _ _ payload _ _ hp ihp =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcp : synthCap S γ payload with
    | none => simp [hcp] at hsyn
    | some pCap =>
      rcases ihp hbhs henv hcp with ⟨hbhs1, hdom1, hexn, hfr⟩
      exact ⟨hbhs1, hdom1, hexn, hfr⟩

  | @tryOk _ _ _ body handler errVar v _ hb ihb =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcb : synthCap S γ body with
    | none => simp [hcb] at hsyn
    | some cb =>
      cases hch : synthCap S (extendCapEnv γ errVar .constShared) handler with
      | none => simp [hcb, hch] at hsyn
      | some ch =>
        simp only [hcb, hch, Option.some.injEq] at hsyn; subst hsyn
        rcases ihb hbhs henv hcb with ⟨hbhs1, hdom1, hvb, hfr⟩
        exact ⟨hbhs1, hdom1, outcomeValid_join_left (out := .ok v) hvb, hfr⟩

  | @tryCatchExn _ _ _ _ body handler errVar _ _ _ _ hb hh ihb ihh =>
    intro γ c hbhs henv hsyn
    simp only [synthCap] at hsyn
    cases hcb : synthCap S γ body with
    | none => simp [hcb] at hsyn
    | some cb =>
      cases hch : synthCap S (extendCapEnv γ errVar .constShared) handler with
      | none => simp [hcb, hch] at hsyn
      | some ch =>
        simp only [hcb, hch, Option.some.injEq] at hsyn; subst hsyn
        rcases ihb hbhs henv hcb with ⟨hbhs1, hdom1, hexn1, hfr1⟩
        dsimp only [OutcomeValid] at hexn1
        rcases ihh hbhs1 (envValid_extend (x := errVar) (envValid_preserve_heap hdom1 henv) hexn1) hch
          with ⟨hbhs2, hdom2, hout2, hfr2⟩
        exact ⟨hbhs2, dom_trans hdom1 hdom2, outcomeValid_join_right hout2, framed_union hfr1 hfr2⟩

/-- Symmetric framing-to-DRF bridge: if branch 1's mutable pool is disjoint from branch 2's
    readable pool and vice versa, their dynamic operational footprints are data-race-free. -/
theorem framedFootprints_drf {h0 : Heap} {r1 m1 r2 m2 : Loc → Prop} {fp1 fp2 : Footprint}
    (hm1_sub : ∀ l, m1 l → r1 l)
    (hm2_sub : ∀ l, m2 l → r2 l)
    (hdisj12 : RegionDisjoint m1 r2)
    (hdisj21 : RegionDisjoint m2 r1)
    (hf1 : FramedFootprint h0 r1 m1 fp1)
    (hf2 : FramedFootprint h0 r2 m2 fp2) :
    ¬ HasDataRace (heapKind h0) fp1 fp2 := by
  rintro ⟨l, huns, hrace⟩
  rcases hrace with ⟨hw1, hrw2⟩ | ⟨hw2, hrw1⟩
  · have hm1 : m1 l := hf1.writes_ok l hw1 huns
    have hr2 : r2 l := by
      cases hrw2 with
      | inl hr => exact hf2.reads_ok l hr huns
      | inr hw => exact hm2_sub l (hf2.writes_ok l hw huns)
    exact hdisj12 l ⟨hm1, hr2⟩
  · have hm2 : m2 l := hf2.writes_ok l hw2 huns
    have hr1 : r1 l := by
      cases hrw1 with
      | inl hr => exact hf1.reads_ok l hr huns
      | inr hw => exact hm1_sub l (hf1.writes_ok l hw huns)
    exact hdisj21 l ⟨hm2, hr1⟩

-- ============================================================================
-- 4. End-to-End `parallel (...)` Fork-Join Static Verification ⇒ Operational DRF
-- ============================================================================

/-- Pre-fork outer lexical binding visible to a structured `parallel (...)` expression. -/
structure OuterBinding where
  val : Val
  cap : Capability
  ty  : ModalTy

def outerValEnv (outer : VarId → Option OuterBinding) : ValEnv :=
  fun x => (outer x).map OuterBinding.val

/-- Semantic `AliasHeap.isDeeplyUnique` condition on outer binding `x` in pre-fork heap `h0`
    (`CallTargetResolver.java:737`): every unsynchronized location `l` reachable from `x` is
    unreachable from any distinct outer binding `y ≠ x`. -/
def DeeplyUniqueBinding (h0 : Heap) (outer : VarId → Option OuterBinding) (x : VarId) : Prop :=
  ∀ b_x l_x l,
    outer x = some b_x →
    b_x.val = .ref l_x →
    Reachable h0 l_x l →
    heapKind h0 l = .unsync →
    ∀ y b_y l_y,
      y ≠ x →
      outer y = some b_y →
      b_y.val = .ref l_y →
      ¬ Reachable h0 l_y l

/-- Well-typed pre-fork heap `h0` with deeply immutable `unsync` region `immRegion`, connecting
    `OuterBinding`s and `ModalKind` (`sendEnv`, `syncEnv`) to concrete object graphs. -/
structure WellTypedPreForkHeap (S : FieldSchema) (sendEnv syncEnv : CrossEnv)
    (outer : VarId → Option OuterBinding) (immRegion : Loc → Prop) (h0 : Heap) : Prop where
  sync_le_send : envLe syncEnv sendEnv
  no_dangling  : ∀ l1 o1 f l2, h0 l1 = some o1 → o1.fields f = .ref l2 → ∃ o2, h0 l2 = some o2
  outer_live   : ∀ x b l, outer x = some b → b.val = .ref l → ∃ o, h0 l = some o
  imm_unsync   : ∀ l, immRegion l → ∃ o, h0 l = some o ∧ o.kind = .unsync
  imm_closed   : ∀ l1 l2 o1 o2 f,
      immRegion l1 → h0 l1 = some o1 → o1.kind = .unsync →
      o1.fields f = .ref l2 → h0 l2 = some o2 → o2.kind = .unsync →
      immRegion l2
  outer_deep_immut : ∀ x b l o,
      outer x = some b → b.cap.guaranteesDeepImmutability = true →
      b.val = .ref l → h0 l = some o → o.kind = .unsync →
      immRegion l
  evalSync_unsync_imm : ∀ x b l o,
      outer x = some b → evalSync sendEnv syncEnv b.ty = true →
      b.val = .ref l → h0 l = some o → o.kind = .unsync →
      immRegion l
  const_field_imm : ∀ l1 l2 o1 o2 f,
      h0 l1 = some o1 → o1.kind = .unsync → S.capOf f = .constShared →
      o1.fields f = .ref l2 → h0 l2 = some o2 → o2.kind = .unsync →
      immRegion l2
  sync_payload_imm : ∀ l1 o1 f l2 o2,
      h0 l1 = some o1 → o1.kind = .syncAtomic →
      o1.fields f = .ref l2 → h0 l2 = some o2 → o2.kind = .unsync →
      S.capOf f = .constShared ∧ immRegion l2
  imm_disjoint_unique_mut : ∀ x b lx l,
      outer x = some b → b.cap = .mutUnique → b.val = .ref lx →
      DeeplyUniqueBinding h0 outer x → Reachable h0 lx l →
      ¬ immRegion l

/-- Effective in-branch capability assigned by `ParallelEffectAnalyzer.onBranchOuterRead`
    (`ParallelEffectAnalyzer.java:251-276`):
    - Moved `unique` `Send` binding (`isMoved = true`): transfers `b.cap`,
    - `qualIsSync` binding (`constShared`/`constUnique` `Send` via `const_shared_send_is_sync`,
      or inherently `Sync` type): shared as `.constShared`,
    - Unmoved `unique` `Send` binding (`BIP043-D7` scoped read-only borrow): loaned as
      `.constBorrowed` via `Capability.implicitTransfer b.cap .constBorrowed = some .loan`. -/
def branchOuterCap (sendEnv syncEnv : CrossEnv) (b : OuterBinding) (isMoved : Bool) :
    Option Capability :=
  if isMoved then
    if b.cap.isUnique && evalSend sendEnv b.ty then some b.cap else none
  else if qualIsSync sendEnv syncEnv b.cap b.ty then
    some .constShared
  else if b.cap.isUnique && evalSend sendEnv b.ty then
    (Capability.implicitTransfer b.cap .constBorrowed).map (fun _ => .constBorrowed)
  else
    none

/-- Purely static N-way `parallel (...)` fork-join checker (`ParallelEffectAnalyzer.evalParallel`,
    `ParallelEffectAnalyzer.java:283-465`). -/
structure ValidParallelFork (n : Nat) (S : FieldSchema) (sendEnv syncEnv : CrossEnv)
    (outer : VarId → Option OuterBinding) (h0 : Heap)
    (exprs : Fin n → ParExpr) where
  used  : Fin n → VarId → Bool
  moved : Fin n → VarId → Bool
  moved_implies_used : ∀ (i : Fin n) (x : VarId), moved i x = true → used i x = true
  moved_deeply_unique : ∀ (i : Fin n) (x : VarId) (b : OuterBinding),
      moved i x = true → outer x = some b →
      b.cap = .mutUnique ∧ DeeplyUniqueBinding h0 outer x
  cross_branch_disjoint : ∀ (i j : Fin n) (x : VarId),
      i ≠ j → moved i x = true → used j x = false ∧ moved j x = false
  branch_typed : ∀ i : Fin n,
      ∃ retCap : Capability,
        retCap.isBorrowed = false ∧
        synthCap S
          (fun x =>
            if used i x then
              match outer x with
              | none   => none
              | some b => branchOuterCap sendEnv syncEnv b (moved i x)
            else
              none)
          (exprs i) = some retCap

def branchCapEnv {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {h0 : Heap} {exprs : Fin n → ParExpr}
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (i : Fin n) : CapEnv :=
  fun x =>
    if F.used i x then
      match outer x with
      | none   => none
      | some b => branchOuterCap sendEnv syncEnv b (F.moved i x)
    else
      none

/-- Disjoint per-worker allocation arenas for fresh objects created during branch execution. -/
structure WorkerArenas (n : Nat) (h0 : Heap) where
  arena          : Fin n → Loc → Prop
  fresh_above_h0 : ∀ (i : Fin n) (l : Loc), arena i l → h0 l = none
  arena_disjoint : ∀ (i j : Fin n), i ≠ j → RegionDisjoint (arena i) (arena j)

def branchMutPool {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {h0 : Heap} {exprs : Fin n → ParExpr}
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0) (i : Fin n) (l : Loc) : Prop :=
  A.arena i l
  ∨ ∃ x b lx,
      F.moved i x = true ∧ outer x = some b ∧ b.val = .ref lx ∧
      Reachable h0 lx l ∧ (∃ o, h0 l = some o ∧ o.kind = .unsync)

def branchReadPool {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {h0 : Heap} {exprs : Fin n → ParExpr}
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0) (immRegion : Loc → Prop) (i : Fin n) (l : Loc) : Prop :=
  branchMutPool F A i l
  ∨ immRegion l
  ∨ ∃ x b lx,
      F.used i x = true ∧ F.moved i x = false ∧ outer x = some b ∧ b.val = .ref lx ∧
      Reachable h0 lx l ∧ (∃ o, h0 l = some o ∧ o.kind = .unsync)

private theorem preFork_satisfies_branchHeapState
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0) (i : Fin n) :
    BranchHeapState S (A.arena i) (branchReadPool F A immRegion i)
      (branchMutPool F A i) immRegion h0 h0 where
  arena_sub_mut := fun _ ha => Or.inl ha
  mut_sub_read  := fun _ hm => Or.inl hm
  imm_sub_read  := fun _ hi => Or.inr (Or.inl hi)
  imm_mut_disjoint := fun l ⟨himm, hmut⟩ => by
    cases hmut with
    | inl ha =>
      rcases hwt.imm_unsync l himm with ⟨o, hlo, _⟩
      rw [A.fresh_above_h0 i l ha] at hlo; nomatch hlo
    | inr hmv =>
      rcases hmv with ⟨x, b, lx, hmov, hout, href, hreach, _⟩
      rcases F.moved_deeply_unique i x b hmov hout with ⟨hcap, hdu⟩
      exact hwt.imm_disjoint_unique_mut x b lx l hout hcap href hdu hreach himm
  no_dangling := hwt.no_dangling
  sync_kind_same := fun l o hl hk => by simp [heapKind, hl, hk]
  outside_unmodified := fun _ _ _ => rfl
  read_closed := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2 => by
    rcases hr1 with hmut | himm | hused
    · cases hmut with
      | inl ha =>
        rw [A.fresh_above_h0 i l1 ha] at hl1; nomatch hl1
      | inr hmv =>
        rcases hmv with ⟨x, b, lx, hmov, hout, href, hr_lx, _⟩
        exact Or.inl (Or.inr ⟨x, b, lx, hmov, hout, href,
          hr_lx.step_right f hl1 hk1 hfv, ⟨o2, hl2, hk2⟩⟩)
    · exact Or.inr (Or.inl (hwt.imm_closed l1 l2 o1 o2 f himm hl1 hk1 hfv hl2 hk2))
    · rcases hused with ⟨x, b, lx, hus, hnmov, hout, href, hr_lx, _⟩
      exact Or.inr (Or.inr ⟨x, b, lx, hus, hnmov, hout, href,
        hr_lx.step_right f hl1 hk1 hfv, ⟨o2, hl2, hk2⟩⟩)
  mut_closed := fun l1 l2 o1 o2 f hm1 hl1 hk1 _ hfv hl2 hk2 => by
    cases hm1 with
    | inl ha =>
      rw [A.fresh_above_h0 i l1 ha] at hl1; nomatch hl1
    | inr hmv =>
      rcases hmv with ⟨x, b, lx, hmov, hout, href, hr_lx, _⟩
      exact Or.inr ⟨x, b, lx, hmov, hout, href,
        hr_lx.step_right f hl1 hk1 hfv, ⟨o2, hl2, hk2⟩⟩
  const_field_imm := fun l1 l2 o1 o2 f _ hl1 hk1 hfc hfv hl2 hk2 =>
    hwt.const_field_imm l1 l2 o1 o2 f hl1 hk1 hfc hfv hl2 hk2
  imm_closed := hwt.imm_closed
  sync_field_const_imm := fun l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2 =>
    hwt.sync_payload_imm l1 o1 f l2 o2 hl1 hk1 hfv hl2 hk2

private theorem preFork_envValid
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0) (i : Fin n) :
    EnvValid (branchReadPool F A immRegion i) (branchMutPool F A i) immRegion h0
      (branchCapEnv F i) (outerValEnv outer) := by
  intro x c hγ
  unfold branchCapEnv at hγ
  cases hus : F.used i x with
  | false => simp [hus] at hγ
  | true =>
    simp only [hus, ↓reduceIte] at hγ
    cases hout : outer x with
    | none => simp [hout] at hγ
    | some b =>
      simp only [hout] at hγ
      refine ⟨b.val, by simp [outerValEnv, hout], ?_⟩
      cases hval : b.val with
      | scalar _ | nullVal => trivial
      | ref lx =>
        rcases hwt.outer_live x b lx hout hval with ⟨o, hlo⟩
        refine ⟨o, hlo, fun huns => ?_⟩
        unfold branchOuterCap at hγ
        cases hmov : F.moved i x with
        | true =>
          simp only [hmov, ↓reduceIte] at hγ
          rcases F.moved_deeply_unique i x b hmov hout with ⟨hcap, _⟩
          cases hcond : (b.cap.isUnique && evalSend sendEnv b.ty) with
          | false => simp [hcond] at hγ
          | true =>
            simp only [hcond, ↓reduceIte, Option.some.injEq] at hγ
            subst hγ
            have hmut_lx : branchMutPool F A i lx :=
              Or.inr ⟨x, b, lx, hmov, hout, hval, Reachable.refl lx, ⟨o, hlo, huns⟩⟩
            rw [hcap]
            exact ⟨Or.inl hmut_lx, fun _ => hmut_lx, fun hd => Bool.noConfusion hd⟩
        | false =>
          simp only [hmov, Bool.false_eq_true, ↓reduceIte] at hγ
          cases hqs : qualIsSync sendEnv syncEnv b.cap b.ty with
          | true =>
            simp only [hqs, ↓reduceIte, Option.some.injEq] at hγ
            subst hγ
            have himm_lx : immRegion lx := by
              unfold qualIsSync at hqs
              cases hdi : b.cap.guaranteesDeepImmutability with
              | true =>
                exact hwt.outer_deep_immut x b lx o hout hdi hval hlo huns
              | false =>
                simp only [hdi, Bool.false_eq_true, ↓reduceIte] at hqs
                exact hwt.evalSync_unsync_imm x b lx o hout hqs hval hlo huns
            exact ⟨Or.inr (Or.inl himm_lx),
                   fun hm => Bool.noConfusion hm,
                   fun _ => himm_lx⟩
          | false =>
            simp only [hqs, Bool.false_eq_true, ↓reduceIte] at hγ
            cases hloan : (b.cap.isUnique && evalSend sendEnv b.ty) with
            | false => simp [hloan] at hγ
            | true =>
              simp only [hloan, ↓reduceIte] at hγ
              have hbor : c = .constBorrowed := by
                cases htr : Capability.implicitTransfer b.cap .constBorrowed with
                | none => simp [htr] at hγ
                | some _ =>
                  simp only [htr, Option.map_some, Option.some.injEq] at hγ
                  exact hγ.symm
              subst hbor
              have hread_lx : branchReadPool F A immRegion i lx :=
                Or.inr (Or.inr ⟨x, b, lx, hus, hmov, hout, hval,
                  Reachable.refl lx, ⟨o, hlo, huns⟩⟩)
              exact ⟨hread_lx,
                     fun hm => Bool.noConfusion hm,
                     fun hd => Bool.noConfusion hd⟩

/-- Key Cross-Branch Partition Theorem: derived (NOT assumed) from `ValidParallelFork`,
    `DeeplyUniqueBinding`, `WellTypedPreForkHeap`, and `WorkerArenas`:
    for any distinct branches `i ≠ j`, branch `i`'s mutable region is completely disjoint
    from branch `j`'s readable region. -/
theorem branchMutPool_disjoint_sibling_readPool
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0)
    {i j : Fin n} (hij : i ≠ j) :
    RegionDisjoint (branchMutPool F A i) (branchReadPool F A immRegion j) := by
  rintro l ⟨hmut_i, hread_j⟩
  cases hmut_i with
  | inl ha_i =>
    have hnone : h0 l = none := A.fresh_above_h0 i l ha_i
    rcases hread_j with hmut_j | himm | hused_j
    · cases hmut_j with
      | inl ha_j => exact A.arena_disjoint i j hij l ⟨ha_i, ha_j⟩
      | inr hmv_j =>
        rcases hmv_j with ⟨_, _, _, _, _, _, _, ⟨o, hlo, _⟩⟩
        rw [hnone] at hlo; nomatch hlo
    · rcases hwt.imm_unsync l himm with ⟨o, hlo, _⟩
      rw [hnone] at hlo; nomatch hlo
    · rcases hused_j with ⟨_, _, _, _, _, _, _, _, ⟨o, hlo, _⟩⟩
      rw [hnone] at hlo; nomatch hlo
  | inr hmv_i =>
    rcases hmv_i with ⟨x, bx, lx, hmov_ix, hout_x, href_x, hreach_x, ⟨o, hlo, huns_o⟩⟩
    have hk0_l : heapKind h0 l = .unsync := by simp [heapKind, hlo, huns_o]
    rcases F.moved_deeply_unique i x bx hmov_ix hout_x with ⟨hcap_x, hdu_x⟩
    rcases F.cross_branch_disjoint i j x hij hmov_ix with ⟨hnused_jx, hnmov_jx⟩
    rcases hread_j with hmut_j | himm | hused_j
    · cases hmut_j with
      | inl ha_j =>
        rw [A.fresh_above_h0 j l ha_j] at hlo; nomatch hlo
      | inr hmv_j =>
        rcases hmv_j with ⟨y, by_, ly, hmov_jy, hout_y, href_y, hreach_y, _⟩
        have hyx : y ≠ x := by
          intro heq; subst heq; rw [hnmov_jx] at hmov_jy; exact Bool.noConfusion hmov_jy
        exact hdu_x bx lx l hout_x href_x hreach_x hk0_l y by_ ly hyx hout_y href_y hreach_y
    · exact hwt.imm_disjoint_unique_mut x bx lx l hout_x hcap_x href_x hdu_x hreach_x himm
    · rcases hused_j with ⟨y, by_, ly, hus_jy, _, hout_y, href_y, hreach_y, _⟩
      have hyx : y ≠ x := by
        intro heq; subst heq; rw [hnused_jx] at hus_jy; exact Bool.noConfusion hus_jy
      exact hdu_x bx lx l hout_x href_x hreach_x hk0_l y by_ ly hyx hout_y href_y hreach_y

/-- Headline End-to-End Operational DRF Theorem (`BIP043` + `BIP053` + `BIP028`):
    Given ANY N-way `parallel (e_0, ..., e_{n-1})` expression that passes static verification
    (`ValidParallelFork`) over a `WellTypedPreForkHeap`, for ANY distinct branches `i ≠ j`
    evaluating operationally (`EvalParExpr`) — including arbitrary-depth field reads, mutable
    field updates on `move`d subgraphs, fresh branch-local allocations, concurrent `syncAtomic`
    updates, and `BIP028` exception throwing/catching — their dynamic footprints are guaranteed
    data-race-free (`¬ HasDataRace (heapKind h0) fp_i fp_j`). -/
theorem checked_parallel_operational_drf
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0)
    {i j : Fin n} (hij : i ≠ j)
    {hi' hj' : Heap} {outi outj : Outcome} {fpi fpj : Footprint}
    (hevi : EvalParExpr (A.arena i) h0 (outerValEnv outer) (exprs i) hi' outi fpi)
    (hevj : EvalParExpr (A.arena j) h0 (outerValEnv outer) (exprs j) hj' outj fpj) :
    ¬ HasDataRace (heapKind h0) fpi fpj := by
  rcases F.branch_typed i with ⟨retI, _, hsynI⟩
  rcases F.branch_typed j with ⟨retJ, _, hsynJ⟩
  have hbhsI := preFork_satisfies_branchHeapState hwt F A i
  have hbhsJ := preFork_satisfies_branchHeapState hwt F A j
  have henvI := preFork_envValid hwt F A i
  have henvJ := preFork_envValid hwt F A j
  rcases evalParExpr_frame_sound hevi hbhsI henvI hsynI with ⟨_, _, _, hfri⟩
  rcases evalParExpr_frame_sound hevj hbhsJ henvJ hsynJ with ⟨_, _, _, hfrj⟩
  exact framedFootprints_drf
    (fun _ hm => Or.inl hm)
    (fun _ hm => Or.inl hm)
    (branchMutPool_disjoint_sibling_readPool hwt F A hij)
    (branchMutPool_disjoint_sibling_readPool hwt F A hij.symm)
    hfri hfrj

/-- Multi-branch operational DRF across all pairs `i ≠ j` in an N-branch `parallel (...)`. -/
theorem parallel_multi_drf
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0)
    (hOut : Fin n → Heap) (outs : Fin n → Outcome) (fps : Fin n → Footprint)
    (hevals : ∀ k : Fin n,
      EvalParExpr (A.arena k) h0 (outerValEnv outer) (exprs k) (hOut k) (outs k) (fps k)) :
    ∀ (i j : Fin n), i ≠ j → ¬ HasDataRace (heapKind h0) (fps i) (fps j) :=
  fun _ _ hij => checked_parallel_operational_drf hwt F A hij (hevals _) (hevals _)

/-- Operational Scoped-Borrow Memory Preservation Theorem (`BIP043-D7`):
    When an outer variable `x` is NOT moved into branch `i` (`F.moved i x = false` — including
    any `unique` `Send` binding loaned as a scoped `.constBorrowed` across `parallel (...)`),
    then for EVERY unsynchronized object `l` reachable from `x` in `h0`:
      1. Branch `i` never writes to `l` (`¬ fpi.writes l`), and
      2. Every heap cell `hi' l` in `x`'s reachable object graph is bit-for-bit identical to
         `h0 l` after branch `i` finishes (`hi' l = h0 l`), justifying full restoration of
         post-join `unique` ownership on the parent thread. -/
theorem scoped_borrow_operational_unmodified
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0)
    (i : Fin n) {x : VarId} {bx : OuterBinding} {lx l : Loc}
    (hout_x : outer x = some bx)
    (href_x : bx.val = .ref lx)
    (hunmoved : F.moved i x = false)
    (hreach : Reachable h0 lx l)
    (huns : heapKind h0 l = .unsync)
    {hi' : Heap} {outi : Outcome} {fpi : Footprint}
    (hevi : EvalParExpr (A.arena i) h0 (outerValEnv outer) (exprs i) hi' outi fpi) :
    ¬ fpi.writes l ∧ hi' l = h0 l := by
  rcases F.branch_typed i with ⟨retI, _, hsynI⟩
  have hbhs0 := preFork_satisfies_branchHeapState hwt F A i
  have henv0 := preFork_envValid hwt F A i
  rcases evalParExpr_frame_sound hevi hbhs0 henv0 hsynI with ⟨hbhs', _, _, hfri⟩
  have hlive_reach : ∀ {a b : Loc}, Reachable h0 a b → (∃ oa, h0 a = some oa) → ∃ ob, h0 b = some ob := by
    intro a b hr
    induction hr with
    | refl _ => exact id
    | step f' ha' _ hfv' _ ih =>
      intro _; exact ih (hwt.no_dangling _ _ f' _ ha' hfv')
  rcases hlive_reach hreach (hwt.outer_live x bx lx hout_x href_x) with ⟨ol, hlo⟩
  have hnot_mut : ¬ branchMutPool F A i l := by
    intro hmut
    cases hmut with
    | inl ha =>
      rw [A.fresh_above_h0 i l ha] at hlo; nomatch hlo
    | inr hmv =>
      rcases hmv with ⟨y, by_, ly, hmov_y, hout_y, href_y, hreach_y, _⟩
      rcases F.moved_deeply_unique i y by_ hmov_y hout_y with ⟨_, hdu_y⟩
      have hxy : x ≠ y := by
        intro heq; subst heq; rw [hunmoved] at hmov_y; exact Bool.noConfusion hmov_y
      exact hdu_y by_ ly l hout_y href_y hreach_y huns x bx lx hxy hout_x href_x hreach
  exact ⟨fun hw => hnot_mut (hfri.writes_ok l hw huns),
         hbhs'.outside_unmodified l hnot_mut huns⟩

/-- Combined N-branch Scoped-Borrow DRF & Memory-Preservation Theorem
    (referenced by `ParallelEffectAnalyzer.java`): across all branches `i` of `parallel (...)`,
    sibling executions are data-race-free AND any unmoved `unique` `Send` variable `x` loaned as
    a scoped `constBorrowed` has every reachable unsynchronized cell both unwritten and
    bit-for-bit equal to `h0` at join. -/
theorem scoped_borrow_drf_and_unwritten
    {n : Nat} {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {outer : VarId → Option OuterBinding} {immRegion : Loc → Prop}
    {h0 : Heap} {exprs : Fin n → ParExpr}
    (hwt : WellTypedPreForkHeap S sendEnv syncEnv outer immRegion h0)
    (F : ValidParallelFork n S sendEnv syncEnv outer h0 exprs)
    (A : WorkerArenas n h0)
    (hOut : Fin n → Heap) (outs : Fin n → Outcome) (fps : Fin n → Footprint)
    (hevals : ∀ k : Fin n,
      EvalParExpr (A.arena k) h0 (outerValEnv outer) (exprs k) (hOut k) (outs k) (fps k))
    {x : VarId} {bx : OuterBinding} {lx : Loc}
    (hout_x : outer x = some bx)
    (href_x : bx.val = .ref lx)
    (hunmoved_all : ∀ k : Fin n, F.moved k x = false) :
    (∀ (i j : Fin n), i ≠ j → ¬ HasDataRace (heapKind h0) (fps i) (fps j))
    ∧ (∀ (k : Fin n) (l : Loc), Reachable h0 lx l → heapKind h0 l = .unsync →
        ¬ (fps k).writes l ∧ hOut k l = h0 l) :=
  ⟨parallel_multi_drf hwt F A hOut outs fps hevals,
   fun k _ hreach huns =>
     scoped_borrow_operational_unmodified hwt F A k hout_x href_x
       (hunmoved_all k) hreach huns (hevals k)⟩

-- ============================================================================
-- 5. Disjoint Slice In-Place Operational DRF & Deep-Uniqueness Counterexample
-- ============================================================================

/-- Operational verification of `std/parallel` disjoint in-place slice mutation (`forEachSlice`):
    Given an array of injective `unsync` element locations `slotLoc : Nat → Loc` whose stored
    references (if any) only point to `constShared` immutable values in `immRegion`, two workers
    operating on non-overlapping half-open index ranges `[lo1, hi1)` and `[lo2, hi2)`
    (`hi1 ≤ lo2 ∨ hi2 ≤ lo1`) execute arbitrary well-typed `EvalParExpr` programs free of data
    races, and each worker preserves every array slot outside its own `[lo, hi)` slice. -/
structure WellTypedSliceArray (S : FieldSchema) (immRegion : Loc → Prop) (h0 : Heap)
    (slotLoc : Nat → Loc) : Prop where
  no_dangling : ∀ l1 o1 f l2, h0 l1 = some o1 → o1.fields f = .ref l2 → ∃ o2, h0 l2 = some o2
  slot_inj    : ∀ a b, slotLoc a = slotLoc b → a = b
  slot_unsync : ∀ k, ∃ o, h0 (slotLoc k) = some o ∧ o.kind = .unsync
  slot_not_imm : ∀ k, ¬ immRegion (slotLoc k)
  slot_fields_const : ∀ k o f l2 o2,
      h0 (slotLoc k) = some o → o.fields f = .ref l2 →
      h0 l2 = some o2 → o2.kind = .unsync →
      S.capOf f = .constShared
  imm_unsync : ∀ l, immRegion l → ∃ o, h0 l = some o ∧ o.kind = .unsync
  imm_closed : ∀ l1 l2 o1 o2 f,
      immRegion l1 → h0 l1 = some o1 → o1.kind = .unsync →
      o1.fields f = .ref l2 → h0 l2 = some o2 → o2.kind = .unsync →
      immRegion l2
  const_field_imm : ∀ l1 l2 o1 o2 f,
      h0 l1 = some o1 → o1.kind = .unsync → S.capOf f = .constShared →
      o1.fields f = .ref l2 → h0 l2 = some o2 → o2.kind = .unsync →
      immRegion l2
  sync_payload_imm : ∀ l1 o1 f l2 o2,
      h0 l1 = some o1 → o1.kind = .syncAtomic →
      o1.fields f = .ref l2 → h0 l2 = some o2 → o2.kind = .unsync →
      S.capOf f = .constShared ∧ immRegion l2

def sliceMutPool (arena : Loc → Prop) (slotLoc : Nat → Loc) (lo hi : Nat) (l : Loc) : Prop :=
  arena l ∨ ∃ k, lo ≤ k ∧ k < hi ∧ l = slotLoc k

def sliceReadPool (arena immRegion : Loc → Prop) (slotLoc : Nat → Loc) (lo hi : Nat)
    (l : Loc) : Prop :=
  sliceMutPool arena slotLoc lo hi l ∨ immRegion l

private theorem slice_satisfies_branchHeapState
    {S : FieldSchema} {immRegion arena : Loc → Prop} {h0 : Heap} {slotLoc : Nat → Loc}
    (harr : WellTypedSliceArray S immRegion h0 slotLoc)
    (hfresh : ∀ l, arena l → h0 l = none)
    (lo hi : Nat) :
    BranchHeapState S arena (sliceReadPool arena immRegion slotLoc lo hi)
      (sliceMutPool arena slotLoc lo hi) immRegion h0 h0 where
  arena_sub_mut := fun _ ha => Or.inl ha
  mut_sub_read  := fun _ hm => Or.inl hm
  imm_sub_read  := fun _ hi_l => Or.inr hi_l
  imm_mut_disjoint := fun l ⟨himm, hmut⟩ => by
    cases hmut with
    | inl ha =>
      rcases harr.imm_unsync l himm with ⟨o, hlo, _⟩
      rw [hfresh l ha] at hlo; nomatch hlo
    | inr hsl =>
      rcases hsl with ⟨k, _, _, rfl⟩
      exact harr.slot_not_imm k himm
  no_dangling := harr.no_dangling
  sync_kind_same := fun l o hl hk => by simp [heapKind, hl, hk]
  outside_unmodified := fun _ _ _ => rfl
  read_closed := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2 => by
    cases hr1 with
    | inl hmut =>
      cases hmut with
      | inl ha => rw [hfresh l1 ha] at hl1; nomatch hl1
      | inr hsl =>
        rcases hsl with ⟨k, _, _, rfl⟩
        have hfc := harr.slot_fields_const k o1 f l2 o2 hl1 hfv hl2 hk2
        exact Or.inr (harr.const_field_imm (slotLoc k) l2 o1 o2 f hl1 hk1 hfc hfv hl2 hk2)
    | inr himm =>
      exact Or.inr (harr.imm_closed l1 l2 o1 o2 f himm hl1 hk1 hfv hl2 hk2)
  mut_closed := fun l1 l2 o1 o2 f hm1 hl1 _ hfm hfv hl2 hk2 => by
    cases hm1 with
    | inl ha => rw [hfresh l1 ha] at hl1; nomatch hl1
    | inr hsl =>
      rcases hsl with ⟨k, _, _, rfl⟩
      have hfc := harr.slot_fields_const k o1 f l2 o2 hl1 hfv hl2 hk2
      rw [hfc] at hfm; exact Bool.noConfusion hfm
  const_field_imm := fun l1 l2 o1 o2 f _ hl1 hk1 hfc hfv hl2 hk2 =>
    harr.const_field_imm l1 l2 o1 o2 f hl1 hk1 hfc hfv hl2 hk2
  imm_closed := harr.imm_closed
  sync_field_const_imm := fun l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2 =>
    harr.sync_payload_imm l1 o1 f l2 o2 hl1 hk1 hfv hl2 hk2

theorem disjoint_inplace_operational_drf
    {S : FieldSchema} {immRegion arena1 arena2 : Loc → Prop} {h0 : Heap} {slotLoc : Nat → Loc}
    (harr : WellTypedSliceArray S immRegion h0 slotLoc)
    (hf1 : ∀ l, arena1 l → h0 l = none)
    (hf2 : ∀ l, arena2 l → h0 l = none)
    (hadisj : RegionDisjoint arena1 arena2)
    {lo1 hi1 lo2 hi2 : Nat} (hnonoverlap : hi1 ≤ lo2 ∨ hi2 ≤ lo1)
    {γ1 γ2 : CapEnv} {ρ1 ρ2 : ValEnv} {e1 e2 : ParExpr} {c1 c2 : Capability}
    (henv1 : EnvValid (sliceReadPool arena1 immRegion slotLoc lo1 hi1)
               (sliceMutPool arena1 slotLoc lo1 hi1) immRegion h0 γ1 ρ1)
    (henv2 : EnvValid (sliceReadPool arena2 immRegion slotLoc lo2 hi2)
               (sliceMutPool arena2 slotLoc lo2 hi2) immRegion h0 γ2 ρ2)
    (hsyn1 : synthCap S γ1 e1 = some c1)
    (hsyn2 : synthCap S γ2 e2 = some c2)
    {h1' h2' : Heap} {out1 out2 : Outcome} {fp1 fp2 : Footprint}
    (hev1 : EvalParExpr arena1 h0 ρ1 e1 h1' out1 fp1)
    (hev2 : EvalParExpr arena2 h0 ρ2 e2 h2' out2 fp2) :
    ¬ HasDataRace (heapKind h0) fp1 fp2
    ∧ (∀ k, (k < lo1 ∨ hi1 ≤ k) → h1' (slotLoc k) = h0 (slotLoc k)) := by
  have hbhs1 := slice_satisfies_branchHeapState harr hf1 lo1 hi1
  have hbhs2 := slice_satisfies_branchHeapState harr hf2 lo2 hi2
  rcases evalParExpr_frame_sound hev1 hbhs1 henv1 hsyn1 with ⟨hbhs1', _, _, hfr1⟩
  rcases evalParExpr_frame_sound hev2 hbhs2 henv2 hsyn2 with ⟨_, _, _, hfr2⟩
  have hdisj12 : RegionDisjoint (sliceMutPool arena1 slotLoc lo1 hi1)
      (sliceReadPool arena2 immRegion slotLoc lo2 hi2) := by
    rintro l ⟨hm1, hr2⟩
    cases hm1 with
    | inl ha1 =>
      rcases hr2 with (ha2 | ⟨k2, _, _, rfl⟩) | himm
      · exact hadisj l ⟨ha1, ha2⟩
      · rcases harr.slot_unsync k2 with ⟨o, hlo, _⟩
        rw [hf1 _ ha1] at hlo; nomatch hlo
      · rcases harr.imm_unsync l himm with ⟨o, hlo, _⟩
        rw [hf1 _ ha1] at hlo; nomatch hlo
    | inr hsl1 =>
      rcases hsl1 with ⟨k1, hlo1, hhi1, rfl⟩
      rcases hr2 with (ha2 | ⟨k2, hlo2, hhi2, heq⟩) | himm
      · rcases harr.slot_unsync k1 with ⟨o, hlo, _⟩
        rw [hf2 _ ha2] at hlo; nomatch hlo
      · have hkeq : k1 = k2 := harr.slot_inj k1 k2 heq
        subst hkeq; omega
      · exact harr.slot_not_imm k1 himm
  have hdisj21 : RegionDisjoint (sliceMutPool arena2 slotLoc lo2 hi2)
      (sliceReadPool arena1 immRegion slotLoc lo1 hi1) := by
    rintro l ⟨hm2, hr1⟩
    cases hm2 with
    | inl ha2 =>
      rcases hr1 with (ha1 | ⟨k1, _, _, rfl⟩) | himm
      · exact hadisj l ⟨ha1, ha2⟩
      · rcases harr.slot_unsync k1 with ⟨o, hlo, _⟩
        rw [hf2 _ ha2] at hlo; nomatch hlo
      · rcases harr.imm_unsync l himm with ⟨o, hlo, _⟩
        rw [hf2 _ ha2] at hlo; nomatch hlo
    | inr hsl2 =>
      rcases hsl2 with ⟨k2, hlo2, hhi2, rfl⟩
      rcases hr1 with (ha1 | ⟨k1, hlo1, hhi1, heq⟩) | himm
      · rcases harr.slot_unsync k2 with ⟨o, hlo, _⟩
        rw [hf1 _ ha1] at hlo; nomatch hlo
      · have hkeq : k2 = k1 := harr.slot_inj k2 k1 heq
        subst hkeq; omega
      · exact harr.slot_not_imm k2 himm
  refine ⟨framedFootprints_drf (fun _ h => Or.inl h) (fun _ h => Or.inl h)
            hdisj12 hdisj21 hfr1 hfr2, ?_⟩
  intro k hout_range
  rcases harr.slot_unsync k with ⟨ok, hlok, huns_k⟩
  have hk0 : heapKind h0 (slotLoc k) = .unsync := by simp [heapKind, hlok, huns_k]
  have hnot_mut1 : ¬ sliceMutPool arena1 slotLoc lo1 hi1 (slotLoc k) := by
    intro hm
    cases hm with
    | inl ha1 => rw [hf1 _ ha1] at hlok; nomatch hlok
    | inr hsl =>
      rcases hsl with ⟨k', hlo', hhi', heq⟩
      have hkeq := harr.slot_inj k k' heq
      subst hkeq; omega
  exact hbhs1'.outside_unmodified (slotLoc k) hnot_mut1 hk0

/-- Alias matching `ParallelEffectAnalyzer.java` cross-reference (`disjoint_inplace_drf`). -/
theorem disjoint_inplace_drf
    {S : FieldSchema} {immRegion arena1 arena2 : Loc → Prop} {h0 : Heap} {slotLoc : Nat → Loc}
    (harr : WellTypedSliceArray S immRegion h0 slotLoc)
    (hf1 : ∀ l, arena1 l → h0 l = none)
    (hf2 : ∀ l, arena2 l → h0 l = none)
    (hadisj : RegionDisjoint arena1 arena2)
    {lo1 hi1 lo2 hi2 : Nat} (hnonoverlap : hi1 ≤ lo2 ∨ hi2 ≤ lo1)
    {γ1 γ2 : CapEnv} {ρ1 ρ2 : ValEnv} {e1 e2 : ParExpr} {c1 c2 : Capability}
    (henv1 : EnvValid (sliceReadPool arena1 immRegion slotLoc lo1 hi1)
               (sliceMutPool arena1 slotLoc lo1 hi1) immRegion h0 γ1 ρ1)
    (henv2 : EnvValid (sliceReadPool arena2 immRegion slotLoc lo2 hi2)
               (sliceMutPool arena2 slotLoc lo2 hi2) immRegion h0 γ2 ρ2)
    (hsyn1 : synthCap S γ1 e1 = some c1)
    (hsyn2 : synthCap S γ2 e2 = some c2)
    {h1' h2' : Heap} {out1 out2 : Outcome} {fp1 fp2 : Footprint}
    (hev1 : EvalParExpr arena1 h0 ρ1 e1 h1' out1 fp1)
    (hev2 : EvalParExpr arena2 h0 ρ2 e2 h2' out2 fp2) :
    ¬ HasDataRace (heapKind h0) fp1 fp2
    ∧ (∀ k, (k < lo1 ∨ hi1 ≤ k) → h1' (slotLoc k) = h0 (slotLoc k)) :=
  disjoint_inplace_operational_drf harr hf1 hf2 hadisj hnonoverlap
    henv1 henv2 hsyn1 hsyn2 hev1 hev2

-- ============================================================================
-- 5b. BIP078-D1: Scoped `const borrowed` Parallel Callback Captures —
--     Non-Circular Operational DRF, Lifecycle Restoration, & 3 Necessity Counterexamples
-- ============================================================================

-- ----------------------------------------------------------------------------
-- Theorem 1: Pure Capability & Static-Checker Soundness (`constBorrowed` is
--            deeply read-only across arbitrarily deep `mutShared` fields and
--            cannot escape into any stored field, exception payload, or `shared` return)
-- ----------------------------------------------------------------------------

/-- `Capability.adaptPath` starting from `.constBorrowed` along ANY field path (even when every
    traversed field is `.mutShared`) always produces a non-mutable capability (`.constBorrowed` or
    `.constShared`). -/
theorem constBorrowed_adaptPath_never_mut (S : FieldSchema) :
    ∀ (path : List FieldIdx) (c : Capability),
      Capability.adaptPath .constBorrowed (path.map S.capOf) = some c →
      c.isMut = false ∧ (c = .constBorrowed ∨ c = .constShared) := by
  intro path
  have hgen :
      ∀ (base : Capability),
        (base = .constBorrowed ∨ base = .constShared) →
        ∀ (p : List FieldIdx) (c : Capability),
          Capability.adaptPath base (p.map S.capOf) = some c →
          c.isMut = false ∧ (c = .constBorrowed ∨ c = .constShared) := by
    intro base hbase p
    induction p generalizing base with
    | nil =>
      intro c hc
      simp only [List.map_nil, Capability.adaptPath, Option.some.injEq] at hc
      subst hc
      rcases hbase with rfl | rfl <;> exact ⟨rfl, by simp⟩
    | cons f rest ih =>
      intro c hc
      simp only [List.map_cons, Capability.adaptPath] at hc
      have hst := S.all_stored f
      cases hstep : Capability.adapt base (S.capOf f) with
      | none => simp [hstep] at hc
      | some cNext =>
        simp only [hstep] at hc
        have hnext : cNext = .constBorrowed ∨ cNext = .constShared := by
          rcases hbase with rfl | rfl <;>
            (revert hst hstep; cases (S.capOf f) <;> cases cNext <;> decide)
        exact ih cNext hnext c hc
  exact hgen .constBorrowed (Or.inl rfl) path

/-- Along any path rooted at a `.constBorrowed` binding, if every traversed field is `.mutShared`
    (e.g., `cache.pages.at(0)`), the adapted capability remains strictly `.constBorrowed`. -/
theorem constBorrowed_adaptPath_mutFields_stays_borrowed (S : FieldSchema) :
    ∀ (path : List FieldIdx),
      (∀ f ∈ path, S.capOf f = .mutShared) →
      Capability.adaptPath .constBorrowed (path.map S.capOf) = some .constBorrowed := by
  intro path
  induction path with
  | nil => intro _; rfl
  | cons f rest ih =>
    intro hall
    have hf : S.capOf f = .mutShared := hall f (List.mem_cons_self ..)
    have hrest : ∀ g ∈ rest, S.capOf g = .mutShared :=
      fun g hg => hall g (List.mem_cons_of_mem f hg)
    simp only [List.map_cons, Capability.adaptPath, hf, Capability.adapt]
    exact ih hrest

/-- Deep Read-Only Static Rejection Theorem:
    No `writeField` expression rooted at a `.constBorrowed` variable `x` — even after traversing
    arbitrarily many `.mutShared` fields `path` — can ever pass `synthCap`. -/
theorem constBorrowed_writeField_rejected (S : FieldSchema) (γ : CapEnv) (x : VarId)
    (hx : γ x = some .constBorrowed) (path : List FieldIdx) (tf : FieldIdx) (rhs : ParExpr) :
    synthCap S γ (.writeField (.readPath (.readVar x) path) tf rhs) = none := by
  simp only [synthCap, hx]
  cases hadapt : Capability.adaptPath .constBorrowed (path.map S.capOf) with
  | none => rfl
  | some cBase =>
    have hnotmut := (constBorrowed_adaptPath_never_mut S path cBase hadapt).1
    cases synthCap S γ rhs with
    | none => rfl
    | some _ => simp [hnotmut]

/-- No-Escape Theorem for `.constBorrowed`:
    1. `.constBorrowed` cannot implicitly transfer to ANY stored (`constShared`/`mutShared`),
       `unique`, or `mutBorrowed` target;
    2. `throwEx` of a `.constBorrowed` value (or any `.mutShared`-field projection of it) is
       statically rejected by `synthCap`;
    3. Storing a `.constBorrowed` value into ANY field of a `mutUnique` object via `writeField`
       is statically rejected by `synthCap`. -/
theorem constBorrowed_no_escape (S : FieldSchema) (γ : CapEnv) (x : VarId)
    (hx : γ x = some .constBorrowed) (path : List FieldIdx)
    (hmutPath : ∀ f ∈ path, S.capOf f = .mutShared) :
    (∀ target : Capability, target ≠ .constBorrowed →
      Capability.implicitTransfer .constBorrowed target = none)
    ∧ synthCap S γ (.throwEx (.readPath (.readVar x) path)) = none
    ∧ ∀ (dst : ParExpr) (tf : FieldIdx),
        synthCap S γ (.writeField dst tf (.readPath (.readVar x) path)) = none := by
  have hpath := constBorrowed_adaptPath_mutFields_stays_borrowed S path hmutPath
  refine ⟨?_, ?_, ?_⟩
  · intro target hne
    cases target <;> first | exact False.elim (hne rfl) | rfl
  · simp only [synthCap, hx, hpath]; rfl
  · intro dst tf
    simp only [synthCap, hx, hpath]
    cases synthCap S γ dst with
    | none => rfl
    | some _ =>
      have hst := S.all_stored tf
      have hno : (Capability.implicitTransfer .constBorrowed (S.capOf tf)).isSome = false := by
        revert hst; cases (S.capOf tf) <;> decide
      simp [hno]

-- ----------------------------------------------------------------------------
-- Theorem 2: Non-Circular End-to-End Caller → Parallel → Caller Lifecycle DRF
--
-- Unlike a circular assumption that places borrowed objects into `immRegion`,
-- here `caller` holds REAL mutable bindings (`mutUnique`, `mutBorrowed`, or
-- `mutShared`) whose multi-hop `Reachable` subgraphs (`callerBorrowPool`) live
-- STRICTLY OUTSIDE `immRegion` (so `mutShared` fields inside `callerBorrowPool`
-- are NOT falsely assumed immutable, and `.constBorrowed` values cannot be
-- promoted to `.constShared` or escaped!).
-- ----------------------------------------------------------------------------

/-- Effective worker-callback capability under `BIP078-D1` scoped `const borrowed` demotion
    (`ParallelEffectAnalyzer.canScopedConstBorrowOuter` + `CoreEffectAnalyzer.evalVarRef`):
    - Already-`Sync` bindings stay `.constShared`;
    - Non-`Sync` `Send` caller bindings (`mut*` or `constBorrowed`) are demoted to `.constBorrowed`;
    - Non-`Send` bindings are rejected (`none`). -/
def demoteForScopedCallback (sendEnv syncEnv : CrossEnv)
    (caller : VarId → Option OuterBinding) (captured : VarId → Bool) : CapEnv :=
  fun x =>
    if captured x then
      match caller x with
      | none => none
      | some b =>
          if qualIsSync sendEnv syncEnv b.cap b.ty then
            some .constShared
          else if evalSend sendEnv b.ty then
            some .constBorrowed
          else
            none
    else
      none

/-- All unsynchronized heap locations reachable (at arbitrary multi-hop depth, including through
    `mutShared` fields and cyclic graphs) from any captured caller binding in `h0`.
    Note: `borrow_closed` is NOT assumed — it is PROVED automatically via `Reachable.step_right`! -/
def callerBorrowPool (h0 : Heap) (caller : VarId → Option OuterBinding)
    (captured : VarId → Bool) (l : Loc) : Prop :=
  ∃ x b lx,
    captured x = true ∧
    caller x = some b ∧
    b.val = .ref lx ∧
    Reachable h0 lx l ∧
    (∃ o, h0 l = some o ∧ o.kind = .unsync)

/-- Combined worker read pool: worker's own disjoint target slice + fresh arena + genuinely
    immutable `immRegion` + `callerBorrowPool` (kept STRICTLY SEPARATE from `immRegion`!). -/
def scopedWorkerReadPool (h0 : Heap) (caller : VarId → Option OuterBinding)
    (captured : VarId → Bool) (arena immRegion : Loc → Prop)
    (slotLoc : Nat → Loc) (lo hi : Nat) (l : Loc) : Prop :=
  sliceMutPool arena slotLoc lo hi l
  ∨ immRegion l
  ∨ callerBorrowPool h0 caller captured l

/-- Well-typed caller heap prior to a `threadsafe` structured parallel HOF call (`BIP078-D1`):
    - `harr` models the mutable target array slots `slotLoc` (e.g. `dst` in `par.forEachChunkMut` /
      `par.fill`, or empty if `lo = hi = 0` for `par.map`) and genuinely immutable `immRegion`;
    - `caller` holds caller-frame mutable bindings (`mutUnique` / `mutBorrowed` / `mutShared`)
      with live references in `h0`;
    - `disjoint_from_target` is the exact transitive reachability disjointness certified statically
      by `CallTransfer` Step 6 (`AliasHeap.mayAlias`) between captured slots and mutable target args. -/
structure ValidScopedParallelCall (S : FieldSchema) (sendEnv syncEnv : CrossEnv)
    (caller : VarId → Option OuterBinding) (captured : VarId → Bool)
    (immRegion : Loc → Prop) (h0 : Heap) (slotLoc : Nat → Loc) : Prop where
  harr : WellTypedSliceArray S immRegion h0 slotLoc
  caller_live : ∀ x b lx,
      captured x = true → caller x = some b → b.val = .ref lx → ∃ o, h0 lx = some o
  caller_deep_immut : ∀ x b lx o,
      captured x = true → caller x = some b → b.cap.guaranteesDeepImmutability = true →
      b.val = .ref lx → h0 lx = some o → o.kind = .unsync →
      immRegion lx
  caller_evalSync_imm : ∀ x b lx o,
      captured x = true → caller x = some b → evalSync sendEnv syncEnv b.ty = true →
      b.val = .ref lx → h0 lx = some o → o.kind = .unsync →
      immRegion lx
  disjoint_from_target : ∀ x b lx k,
      captured x = true → caller x = some b → b.val = .ref lx →
      ¬ Reachable h0 lx (slotLoc k)

private theorem scopedCall_satisfies_branchHeapState
    {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {caller : VarId → Option OuterBinding} {captured : VarId → Bool}
    {immRegion arena : Loc → Prop} {h0 : Heap} {slotLoc : Nat → Loc}
    (hcall : ValidScopedParallelCall S sendEnv syncEnv caller captured immRegion h0 slotLoc)
    (hfresh : ∀ l, arena l → h0 l = none) (lo hi : Nat) :
    BranchHeapState S arena
      (scopedWorkerReadPool h0 caller captured arena immRegion slotLoc lo hi)
      (sliceMutPool arena slotLoc lo hi) immRegion h0 h0 where
  arena_sub_mut := fun _ ha => Or.inl ha
  mut_sub_read  := fun _ hm => Or.inl hm
  imm_sub_read  := fun _ hi_l => Or.inr (Or.inl hi_l)
  imm_mut_disjoint := fun l ⟨himm, hmut⟩ => by
    cases hmut with
    | inl ha =>
      rcases hcall.harr.imm_unsync l himm with ⟨o, hlo, _⟩
      rw [hfresh l ha] at hlo; nomatch hlo
    | inr hsl =>
      rcases hsl with ⟨k, _, _, rfl⟩
      exact hcall.harr.slot_not_imm k himm
  no_dangling := hcall.harr.no_dangling
  sync_kind_same := fun l o hl hk => by simp [heapKind, hl, hk]
  outside_unmodified := fun _ _ _ => rfl
  read_closed := fun l1 l2 o1 o2 f hr1 hl1 hk1 hfv hl2 hk2 => by
    rcases hr1 with hmut | himm | hbor
    · cases hmut with
      | inl ha => rw [hfresh l1 ha] at hl1; nomatch hl1
      | inr hsl =>
        rcases hsl with ⟨k, _, _, rfl⟩
        have hfc := hcall.harr.slot_fields_const k o1 f l2 o2 hl1 hfv hl2 hk2
        exact Or.inr (Or.inl (hcall.harr.const_field_imm (slotLoc k) l2 o1 o2 f hl1 hk1 hfc hfv hl2 hk2))
    · exact Or.inr (Or.inl (hcall.harr.imm_closed l1 l2 o1 o2 f himm hl1 hk1 hfv hl2 hk2))
    · rcases hbor with ⟨x, b, lx, hcap, hcal, href, hreach, _⟩
      exact Or.inr (Or.inr ⟨x, b, lx, hcap, hcal, href,
        hreach.step_right f hl1 hk1 hfv, ⟨o2, hl2, hk2⟩⟩)
  mut_closed := fun l1 l2 o1 o2 f hm1 hl1 _ hfm hfv hl2 hk2 => by
    cases hm1 with
    | inl ha => rw [hfresh l1 ha] at hl1; nomatch hl1
    | inr hsl =>
      rcases hsl with ⟨k, _, _, rfl⟩
      have hfc := hcall.harr.slot_fields_const k o1 f l2 o2 hl1 hfv hl2 hk2
      rw [hfc] at hfm; exact Bool.noConfusion hfm
  const_field_imm := fun l1 l2 o1 o2 f _ hl1 hk1 hfc hfv hl2 hk2 =>
    hcall.harr.const_field_imm l1 l2 o1 o2 f hl1 hk1 hfc hfv hl2 hk2
  imm_closed := hcall.harr.imm_closed
  sync_field_const_imm := fun l1 o1 f hl1 hk1 l2 o2 hfv hl2 hk2 =>
    hcall.harr.sync_payload_imm l1 o1 f l2 o2 hl1 hk1 hfv hl2 hk2

private theorem scopedCall_envValid
    {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {caller : VarId → Option OuterBinding} {captured : VarId → Bool}
    {immRegion arena : Loc → Prop} {h0 : Heap} {slotLoc : Nat → Loc}
    (hcall : ValidScopedParallelCall S sendEnv syncEnv caller captured immRegion h0 slotLoc)
    (lo hi : Nat) :
    EnvValid
      (scopedWorkerReadPool h0 caller captured arena immRegion slotLoc lo hi)
      (sliceMutPool arena slotLoc lo hi) immRegion h0
      (demoteForScopedCallback sendEnv syncEnv caller captured) (outerValEnv caller) := by
  intro x c hγ
  unfold demoteForScopedCallback at hγ
  cases hcap : captured x with
  | false => simp [hcap] at hγ
  | true =>
    simp only [hcap, ↓reduceIte] at hγ
    cases hcal : caller x with
    | none => simp [hcal] at hγ
    | some b =>
      simp only [hcal] at hγ
      refine ⟨b.val, by simp [outerValEnv, hcal], ?_⟩
      cases hval : b.val with
      | scalar _ | nullVal => trivial
      | ref lx =>
        rcases hcall.caller_live x b lx hcap hcal hval with ⟨o, hlo⟩
        refine ⟨o, hlo, fun huns => ?_⟩
        cases hqs : qualIsSync sendEnv syncEnv b.cap b.ty with
        | true =>
          simp only [hqs, ↓reduceIte, Option.some.injEq] at hγ
          subst hγ
          have himm_lx : immRegion lx := by
            unfold qualIsSync at hqs
            cases hdi : b.cap.guaranteesDeepImmutability with
            | true => exact hcall.caller_deep_immut x b lx o hcap hcal hdi hval hlo huns
            | false =>
              simp only [hdi, Bool.false_eq_true, ↓reduceIte] at hqs
              exact hcall.caller_evalSync_imm x b lx o hcap hcal hqs hval hlo huns
          exact ⟨Or.inr (Or.inl himm_lx),
                 fun hm => Bool.noConfusion hm,
                 fun _ => himm_lx⟩
        | false =>
          simp only [hqs, Bool.false_eq_true, ↓reduceIte] at hγ
          cases hsend : evalSend sendEnv b.ty with
          | false => simp [hsend] at hγ
          | true =>
            simp only [hsend, ↓reduceIte, Option.some.injEq] at hγ
            subst hγ
            have hbor_lx : callerBorrowPool h0 caller captured lx :=
              ⟨x, b, lx, hcap, hcal, hval, Reachable.refl lx, ⟨o, hlo, huns⟩⟩
            exact ⟨Or.inr (Or.inr hbor_lx),
                   fun hm => Bool.noConfusion hm,
                   fun hd => Bool.noConfusion hd⟩

/-- Disjoint post-join heap merge combining two concurrent workers' mutations on their disjoint
    mutable pools `m1`, `m2`, while leaving every location outside `m1 ∪ m2` identical to `h0`. -/
noncomputable def joinWorkerHeaps (m1 m2 : Loc → Prop) (h0 h1' h2' : Heap) : Heap :=
  open Classical in
  fun l => if m1 l then h1' l else if m2 l then h2' l else h0 l

/-- `BIP078-D1` Non-Circular End-to-End Scoped `const borrowed` Parallel Lifecycle Theorem:
    Starting from a REAL mutable caller heap `h0` (where caller bindings may be `mutShared`,
    `mutBorrowed`, or `mutUnique` and hold arbitrarily nested `mutShared` subgraphs OUTSIDE
    `immRegion`), when two concurrent workers execute arbitrary `synthCap`-checked expressions
    `e1, e2` under `demoteForScopedCallback` over disjoint target slices `[lo1, hi1)` and
    `[lo2, hi2)` and disjoint arenas `arena1, arena2`:
    1. **Operational DRF**: `¬ HasDataRace (heapKind h0) fp1 fp2`;
    2. **Deep Unwritten & Unmodified Borrowed Graph**: for EVERY captured caller binding `x` and
       EVERY unsynchronized location `l` reachable from `x` at ANY depth through `mutShared`
       fields, NEITHER worker writes `l`, and `h1' l = h0 l ∧ h2' l = h0 l`;
    3. **Target Slice Framing**: each worker preserves every target slot outside its own slice;
    4. **Post-Join Caller Restoration**: on the merged post-join heap `hJoin`, EVERY location
       reachable from every captured caller binding `x` is bit-for-bit identical to `h0`, so the
       caller can immediately restore `x` to its original `mut` capability and safely mutate `x`. -/
theorem scoped_const_borrow_full_lifecycle_drf
    {S : FieldSchema} {sendEnv syncEnv : CrossEnv}
    {caller : VarId → Option OuterBinding} {captured : VarId → Bool}
    {immRegion arena1 arena2 : Loc → Prop} {h0 : Heap} {slotLoc : Nat → Loc}
    (hcall : ValidScopedParallelCall S sendEnv syncEnv caller captured immRegion h0 slotLoc)
    (hf1 : ∀ l, arena1 l → h0 l = none)
    (hf2 : ∀ l, arena2 l → h0 l = none)
    (hadisj : RegionDisjoint arena1 arena2)
    {lo1 hi1 lo2 hi2 : Nat} (hnonoverlap : hi1 ≤ lo2 ∨ hi2 ≤ lo1)
    {e1 e2 : ParExpr} {c1 c2 : Capability}
    (hsyn1 : synthCap S (demoteForScopedCallback sendEnv syncEnv caller captured) e1 = some c1)
    (hsyn2 : synthCap S (demoteForScopedCallback sendEnv syncEnv caller captured) e2 = some c2)
    {h1' h2' : Heap} {out1 out2 : Outcome} {fp1 fp2 : Footprint}
    (hev1 : EvalParExpr arena1 h0 (outerValEnv caller) e1 h1' out1 fp1)
    (hev2 : EvalParExpr arena2 h0 (outerValEnv caller) e2 h2' out2 fp2) :
    ¬ HasDataRace (heapKind h0) fp1 fp2
    ∧ (∀ x b lx l,
        captured x = true → caller x = some b → b.val = .ref lx →
        Reachable h0 lx l → heapKind h0 l = .unsync →
        ¬ fp1.writes l ∧ ¬ fp2.writes l ∧ h1' l = h0 l ∧ h2' l = h0 l
        ∧ joinWorkerHeaps (sliceMutPool arena1 slotLoc lo1 hi1)
            (sliceMutPool arena2 slotLoc lo2 hi2) h0 h1' h2' l = h0 l)
    ∧ (∀ k, (k < lo1 ∨ hi1 ≤ k) → h1' (slotLoc k) = h0 (slotLoc k)) := by
  have hbhs1 := scopedCall_satisfies_branchHeapState hcall hf1 lo1 hi1
  have hbhs2 := scopedCall_satisfies_branchHeapState hcall hf2 lo2 hi2
  have henv1 := scopedCall_envValid (arena := arena1) hcall lo1 hi1
  have henv2 := scopedCall_envValid (arena := arena2) hcall lo2 hi2
  rcases evalParExpr_frame_sound hev1 hbhs1 henv1 hsyn1 with ⟨hbhs1', _, _, hfr1⟩
  rcases evalParExpr_frame_sound hev2 hbhs2 henv2 hsyn2 with ⟨hbhs2', _, _, hfr2⟩
  have hdisj12 : RegionDisjoint (sliceMutPool arena1 slotLoc lo1 hi1)
      (scopedWorkerReadPool h0 caller captured arena2 immRegion slotLoc lo2 hi2) := by
    rintro l ⟨hm1, hr2⟩
    cases hm1 with
    | inl ha1 =>
      rcases hr2 with (ha2 | ⟨k2, _, _, rfl⟩) | himm | ⟨_, _, _, _, _, _, _, ⟨o, hlo, _⟩⟩
      · exact hadisj l ⟨ha1, ha2⟩
      · rcases hcall.harr.slot_unsync k2 with ⟨o, hlo, _⟩
        rw [hf1 _ ha1] at hlo; nomatch hlo
      · rcases hcall.harr.imm_unsync l himm with ⟨o, hlo, _⟩
        rw [hf1 _ ha1] at hlo; nomatch hlo
      · rw [hf1 _ ha1] at hlo; nomatch hlo
    | inr hsl1 =>
      rcases hsl1 with ⟨k1, hlo1, hhi1, rfl⟩
      rcases hr2 with (ha2 | ⟨k2, hlo2, hhi2, heq⟩) | himm | ⟨x, b, lx, hcap, hcal, href, hreach, _⟩
      · rcases hcall.harr.slot_unsync k1 with ⟨o, hlo, _⟩
        rw [hf2 _ ha2] at hlo; nomatch hlo
      · have hkeq := hcall.harr.slot_inj k1 k2 heq
        subst hkeq; omega
      · exact hcall.harr.slot_not_imm k1 himm
      · exact hcall.disjoint_from_target x b lx k1 hcap hcal href hreach
  have hdisj21 : RegionDisjoint (sliceMutPool arena2 slotLoc lo2 hi2)
      (scopedWorkerReadPool h0 caller captured arena1 immRegion slotLoc lo1 hi1) := by
    rintro l ⟨hm2, hr1⟩
    cases hm2 with
    | inl ha2 =>
      rcases hr1 with (ha1 | ⟨k1, _, _, rfl⟩) | himm | ⟨_, _, _, _, _, _, _, ⟨o, hlo, _⟩⟩
      · exact hadisj l ⟨ha1, ha2⟩
      · rcases hcall.harr.slot_unsync k1 with ⟨o, hlo, _⟩
        rw [hf2 _ ha2] at hlo; nomatch hlo
      · rcases hcall.harr.imm_unsync l himm with ⟨o, hlo, _⟩
        rw [hf2 _ ha2] at hlo; nomatch hlo
      · rw [hf2 _ ha2] at hlo; nomatch hlo
    | inr hsl2 =>
      rcases hsl2 with ⟨k2, hlo2, hhi2, rfl⟩
      rcases hr1 with (ha1 | ⟨k1, hlo1, hhi1, heq⟩) | himm | ⟨x, b, lx, hcap, hcal, href, hreach, _⟩
      · rcases hcall.harr.slot_unsync k2 with ⟨o, hlo, _⟩
        rw [hf1 _ ha1] at hlo; nomatch hlo
      · have hkeq := hcall.harr.slot_inj k2 k1 heq
        subst hkeq; omega
      · exact hcall.harr.slot_not_imm k2 himm
      · exact hcall.disjoint_from_target x b lx k2 hcap hcal href hreach
  refine ⟨framedFootprints_drf (fun _ h => Or.inl h) (fun _ h => Or.inl h)
            hdisj12 hdisj21 hfr1 hfr2, ?_, ?_⟩
  · intro x b lx l hcap hcal href hreach huns
    have hlive : ∀ {a b' : Loc}, Reachable h0 a b' →
        (∃ oa, h0 a = some oa) → ∃ ob, h0 b' = some ob := by
      intro a b' hr
      induction hr with
      | refl _ => exact id
      | step f' ha' _ hfv' _ ih =>
        intro _; exact ih (hcall.harr.no_dangling _ _ f' _ ha' hfv')
    rcases hlive hreach (hcall.caller_live x b lx hcap hcal href) with ⟨ol, hlo⟩
    have hnot_m1 : ¬ sliceMutPool arena1 slotLoc lo1 hi1 l := by
      intro hm
      cases hm with
      | inl ha1 => rw [hf1 l ha1] at hlo; nomatch hlo
      | inr hsl =>
        rcases hsl with ⟨k, _, _, rfl⟩
        exact hcall.disjoint_from_target x b lx k hcap hcal href hreach
    have hnot_m2 : ¬ sliceMutPool arena2 slotLoc lo2 hi2 l := by
      intro hm
      cases hm with
      | inl ha2 => rw [hf2 l ha2] at hlo; nomatch hlo
      | inr hsl =>
        rcases hsl with ⟨k, _, _, rfl⟩
        exact hcall.disjoint_from_target x b lx k hcap hcal href hreach
    have hjoin_eq :
        joinWorkerHeaps (sliceMutPool arena1 slotLoc lo1 hi1)
          (sliceMutPool arena2 slotLoc lo2 hi2) h0 h1' h2' l = h0 l := by
      unfold joinWorkerHeaps
      simp [hnot_m1, hnot_m2]
    exact ⟨fun hw => hnot_m1 (hfr1.writes_ok l hw huns),
           fun hw => hnot_m2 (hfr2.writes_ok l hw huns),
           hbhs1'.outside_unmodified l hnot_m1 huns,
           hbhs2'.outside_unmodified l hnot_m2 huns,
           hjoin_eq⟩
  · intro k hout_range
    rcases hcall.harr.slot_unsync k with ⟨ok, hlok, huns_k⟩
    have hk0 : heapKind h0 (slotLoc k) = .unsync := by simp [heapKind, hlok, huns_k]
    have hnot_mut1 : ¬ sliceMutPool arena1 slotLoc lo1 hi1 (slotLoc k) := by
      intro hm
      cases hm with
      | inl ha1 => rw [hf1 _ ha1] at hlok; nomatch hlok
      | inr hsl =>
        rcases hsl with ⟨k', hlo', hhi', heq⟩
        have hkeq := hcall.harr.slot_inj k k' heq
        subst hkeq; omega
    exact hbhs1'.outside_unmodified (slotLoc k) hnot_mut1 hk0

-- ----------------------------------------------------------------------------
-- Counterexamples 1–3: Mathematical Necessity of EVERY BIP078-D1 Soundness Guard
-- ----------------------------------------------------------------------------

/-- Field schema where every field is `mutShared` (shared by all counterexample theorems). -/
def raceSchema : FieldSchema where
  capOf      := fun _ => .mutShared
  all_stored := fun _ => rfl

/-- Counterexample 1 (Necessity of Transitive Alias Exclusivity — `CallTransfer` Step 6):
    Caller has `q` (`var 0`, a container at `loc 0` whose `mutShared` field `0` points to shared
    array `loc 2`) and passes `dst` (`var 1`, pointing directly to `loc 2`) as a `mut` argument.
    If transitive reachability disjointness (`disjoint_from_target`) is omitted, worker 1 reading
    `q.f0.f0` through `.constBorrowed` and worker 2 writing `dst.f0` through `.mutBorrowed` BOTH
    pass `synthCap` and exhibit a real operational `HasDataRace` at `loc 2`! -/
def aliasRaceHeap : Heap
  | 0 => some { kind := .unsync, fields := fun _ => .ref 2 }    -- container q -> interior array (2)
  | 2 => some { kind := .unsync, fields := fun _ => .scalar 7 } -- shared interior array (2)
  | _ => none

def aliasRaceEnv : ValEnv
  | 0 => some (.ref 0)    -- q (demoted to constBorrowed)
  | 1 => some (.ref 2)    -- dst (mutBorrowed, aliases q.f0!)
  | 2 => some (.scalar 99) -- fresh mutable payload value
  | _ => none

def aliasReaderExpr : ParExpr := .readPath (.readVar 0) [0, 0]
def aliasWriterExpr : ParExpr := .writeField (.readVar 1) 0 (.readVar 2)

theorem scoped_borrow_without_disjointness_races :
    -- 1. Reader (`constBorrowed`) and writer (`mutBorrowed`) both pass `synthCap`,
    synthCap raceSchema (fun x => if x = 0 then some .constBorrowed else none) aliasReaderExpr
      = some .constBorrowed
    ∧ synthCap raceSchema
        (fun x => if x = 1 then some .mutBorrowed else if x = 2 then some .mutShared else none)
        aliasWriterExpr = some .constShared
    -- 2. Reachability disjointness is the EXACT violated condition (`q` reaches `dst = loc 2`),
    ∧ Reachable aliasRaceHeap 0 2
    -- 3. Operational execution exhibits a read-write `HasDataRace` at `loc 2`!
    ∧ ∃ h1' h2' fp1 fp2,
        EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv
          aliasReaderExpr h1' (.ok (.scalar 7)) fp1 ∧
        EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv
          aliasWriterExpr h2' (.ok (.scalar 0)) fp2 ∧
        HasDataRace (heapKind aliasRaceHeap) fp1 fp2 := by
  refine ⟨by decide, by decide,
    Reachable.step 0 rfl rfl rfl (Reachable.refl 2), ?_⟩
  have hev1 : EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv aliasReaderExpr
      aliasRaceHeap (.ok (.scalar 7))
      (Footprint.union Footprint.empty
        (Footprint.union (Footprint.readLoc 0)
          (Footprint.union (Footprint.readLoc 2) Footprint.empty))) :=
    EvalParExpr.readPathOk
      (EvalParExpr.readVar (v := .ref 0) rfl)
      (EvalPath.cons (o := { kind := .unsync, fields := fun _ => .ref 2 }) rfl
        (EvalPath.cons (o := { kind := .unsync, fields := fun _ => .scalar 7 }) rfl
          (EvalPath.nil (.scalar 7))))
  have hev2 : EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv aliasWriterExpr
      (heapWriteField aliasRaceHeap 2 0 (.scalar 99)) (.ok (.scalar 0))
      (Footprint.union (Footprint.union Footprint.empty Footprint.empty) (Footprint.writeLoc 2)) :=
    EvalParExpr.writeFieldOk
      (EvalParExpr.readVar (v := .ref 2) rfl)
      (EvalParExpr.readVar (v := .scalar 99) rfl)
      (o := { kind := .unsync, fields := fun _ => .scalar 7 }) rfl rfl
  refine ⟨_, _, _, _, hev1, hev2, 2, rfl,
    Or.inr ⟨Or.inr rfl, Or.inl (Or.inr (Or.inr (Or.inl rfl)))⟩⟩

/-- Counterexample 2 (Necessity of Non-Escaping `borrowed` Confinement):
    If a `constBorrowed` callback were allowed to escape past the join barrier (e.g., into a
    detached background thread), then once the caller restores `mut` ownership of `q` (`loc 2`)
    after the HOF returns, the caller's post-join write `q.f0 = v` races with the escaped
    `.constBorrowed` reader `q.f0`! -/
theorem scoped_borrow_if_escaped_races_post_join :
    let escapedReader := ParExpr.readPath (.readVar 1) [0]
    let postJoinCallerWrite := ParExpr.writeField (.readVar 1) 0 (.readVar 2)
    synthCap raceSchema (fun x => if x = 1 then some .constBorrowed else none) escapedReader
      = some .constBorrowed
    ∧ synthCap raceSchema
        (fun x => if x = 1 then some .mutUnique else if x = 2 then some .mutShared else none)
        postJoinCallerWrite = some .constShared
    ∧ ∃ h1' h2' fp1 fp2,
        EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv
          escapedReader h1' (.ok (.scalar 7)) fp1 ∧
        EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv
          postJoinCallerWrite h2' (.ok (.scalar 0)) fp2 ∧
        HasDataRace (heapKind aliasRaceHeap) fp1 fp2 := by
  refine ⟨by decide, by decide, ?_⟩
  have hev1 : EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv (.readPath (.readVar 1) [0])
      aliasRaceHeap (.ok (.scalar 7))
      (Footprint.union Footprint.empty (Footprint.union (Footprint.readLoc 2) Footprint.empty)) :=
    EvalParExpr.readPathOk
      (EvalParExpr.readVar (v := .ref 2) rfl)
      (EvalPath.cons (o := { kind := .unsync, fields := fun _ => .scalar 7 }) rfl
        (EvalPath.nil (.scalar 7)))
  have hev2 : EvalParExpr (fun _ => False) aliasRaceHeap aliasRaceEnv
      (.writeField (.readVar 1) 0 (.readVar 2))
      (heapWriteField aliasRaceHeap 2 0 (.scalar 99)) (.ok (.scalar 0))
      (Footprint.union (Footprint.union Footprint.empty Footprint.empty) (Footprint.writeLoc 2)) :=
    EvalParExpr.writeFieldOk
      (EvalParExpr.readVar (v := .ref 2) rfl)
      (EvalParExpr.readVar (v := .scalar 99) rfl)
      (o := { kind := .unsync, fields := fun _ => .scalar 7 }) rfl rfl
  refine ⟨_, _, _, _, hev1, hev2, 2, rfl,
    Or.inr ⟨Or.inr rfl, Or.inl (Or.inr (Or.inl rfl))⟩⟩

/-- Counterexample 3 (Necessity of Non-External / `threadsafe`-HOF Confinement):
    If a local binding `def q = g` (`var 0`) aliases a mutable module global `g` (`var 1`,
    both pointing to `loc 2`) and a non-`threadsafe` HOF mutates `g` directly (not passed as a
    call argument, so invisible to call-site exclusivity) while a worker reads `q` via
    `.constBorrowed`, operational execution exhibits a read-write `HasDataRace` at `loc 2`! -/
def globalAliasEnv : ValEnv
  | 0 => some (.ref 2)     -- local q := g (demoted to constBorrowed)
  | 1 => some (.ref 2)     -- module global g (mutated directly by non-threadsafe HOF)
  | 2 => some (.scalar 42) -- mutable payload written by HOF
  | _ => none

theorem scoped_borrow_with_unconfined_global_races :
    let workerRead := ParExpr.readPath (.readVar 0) [0]
    let hofGlobalWrite := ParExpr.writeField (.readVar 1) 0 (.readVar 2)
    synthCap raceSchema (fun x => if x = 0 then some .constBorrowed else none) workerRead
      = some .constBorrowed
    ∧ synthCap raceSchema
        (fun x => if x = 1 then some .mutShared else if x = 2 then some .mutShared else none)
        hofGlobalWrite = some .constShared
    ∧ ∃ h1' h2' fp1 fp2,
        EvalParExpr (fun _ => False) aliasRaceHeap globalAliasEnv
          workerRead h1' (.ok (.scalar 7)) fp1 ∧
        EvalParExpr (fun _ => False) aliasRaceHeap globalAliasEnv
          hofGlobalWrite h2' (.ok (.scalar 0)) fp2 ∧
        HasDataRace (heapKind aliasRaceHeap) fp1 fp2 := by
  refine ⟨by decide, by decide, ?_⟩
  have hev1 : EvalParExpr (fun _ => False) aliasRaceHeap globalAliasEnv (.readPath (.readVar 0) [0])
      aliasRaceHeap (.ok (.scalar 7))
      (Footprint.union Footprint.empty (Footprint.union (Footprint.readLoc 2) Footprint.empty)) :=
    EvalParExpr.readPathOk
      (EvalParExpr.readVar (v := .ref 2) rfl)
      (EvalPath.cons (o := { kind := .unsync, fields := fun _ => .scalar 7 }) rfl
        (EvalPath.nil (.scalar 7)))
  have hev2 : EvalParExpr (fun _ => False) aliasRaceHeap globalAliasEnv
      (.writeField (.readVar 1) 0 (.readVar 2))
      (heapWriteField aliasRaceHeap 2 0 (.scalar 42)) (.ok (.scalar 0))
      (Footprint.union (Footprint.union Footprint.empty Footprint.empty) (Footprint.writeLoc 2)) :=
    EvalParExpr.writeFieldOk
      (EvalParExpr.readVar (v := .ref 2) rfl)
      (EvalParExpr.readVar (v := .scalar 42) rfl)
      (o := { kind := .unsync, fields := fun _ => .scalar 7 }) rfl rfl
  refine ⟨_, _, _, _, hev1, hev2, 2, rfl,
    Or.inr ⟨Or.inr rfl, Or.inl (Or.inr (Or.inl rfl))⟩⟩

/-- Deep-Uniqueness Necessity / Counterexample Theorem (`CallTargetResolver.java:737`):
    Demonstrates that `synthCap` and `EvalParExpr` are genuinely non-circular: if a hypothetical
    checker checked only syntactic variable disjointness (`var 0 ≠ var 1`), shallow root pointer
    distinctness (`loc 0 ≠ loc 1`), and `synthCap` (`mutUnique` wrappers with a `mutShared`
    interior cell `loc 2`), omitting `DeeplyUniqueBinding`, then two parallel branches DO pass
    `synthCap` and DO produce a real operational `HasDataRace` at shared interior cell `2`. -/
def raceHeap0 : Heap
  | 0 => some { kind := .unsync, fields := fun _ => .ref 2 }    -- box0 -> sharedCell (2)
  | 1 => some { kind := .unsync, fields := fun _ => .ref 2 }    -- box1 -> sharedCell (2)
  | 2 => some { kind := .unsync, fields := fun _ => .scalar 0 } -- sharedCell.f0 = 0
  | _ => none

def raceOuter : VarId → Option OuterBinding
  | 0 => some { val := .ref 0, cap := .mutUnique, ty := .scalar }
  | 1 => some { val := .ref 1, cap := .mutUnique, ty := .scalar }
  | _ => none

def raceBranch0 : ParExpr := .writeField (.readPath (.readVar 0) [0]) 0 (.readVar 0)
def raceBranch1 : ParExpr := .writeField (.readPath (.readVar 1) [0]) 0 (.readVar 1)

theorem shallow_unique_without_deep_unique_races :
    -- 1. Both roots are distinct (`0 ≠ 1`, shallow root uniqueness holds),
    (0 : Loc) ≠ 1
    -- 2. Branch 0 and Branch 1 touch disjoint variable environments and both pass `synthCap`,
    ∧ synthCap raceSchema (fun x => if x = 0 then some .mutUnique else none) raceBranch0
        = some .constShared
    ∧ synthCap raceSchema (fun x => if x = 1 then some .mutUnique else none) raceBranch1
        = some .constShared
    -- 3. `DeeplyUniqueBinding` is the exact condition violated (`box0` and `box1` alias `2`),
    ∧ ¬ DeeplyUniqueBinding raceHeap0 raceOuter 0
    -- 4. Operational execution (`EvalParExpr`) exhibits an unsynchronized write-write data race!
    ∧ ∃ h0' h1' fp0 fp1,
        EvalParExpr (fun _ => False) raceHeap0 (outerValEnv raceOuter)
          raceBranch0 h0' (.ok (.scalar 0)) fp0 ∧
        EvalParExpr (fun _ => False) raceHeap0 (outerValEnv raceOuter)
          raceBranch1 h1' (.ok (.scalar 0)) fp1 ∧
        HasDataRace (heapKind raceHeap0) fp0 fp1 := by
  refine ⟨by decide, by decide, by decide, ?_, ?_⟩
  · intro hdu
    have hr02 : Reachable raceHeap0 0 2 :=
      Reachable.step 0 rfl rfl rfl (Reachable.refl 2)
    have hr12 : Reachable raceHeap0 1 2 :=
      Reachable.step 0 rfl rfl rfl (Reachable.refl 2)
    exact hdu { val := .ref 0, cap := .mutUnique, ty := .scalar } 0 2 rfl rfl hr02 rfl
      1 { val := .ref 1, cap := .mutUnique, ty := .scalar } 1 (by decide) rfl rfl hr12
  · have hev0 : EvalParExpr (fun _ => False) raceHeap0 (outerValEnv raceOuter) raceBranch0
        (heapWriteField raceHeap0 2 0 (.ref 0)) (.ok (.scalar 0))
        (Footprint.union
          (Footprint.union
            (Footprint.union Footprint.empty
              (Footprint.union (Footprint.readLoc 0) Footprint.empty))
            Footprint.empty)
          (Footprint.writeLoc 2)) := by
      refine EvalParExpr.writeFieldOk ?_ (EvalParExpr.readVar (v := .ref 0) rfl)
        (o := { kind := .unsync, fields := fun _ => .scalar 0 }) rfl rfl
      exact EvalParExpr.readPathOk
        (EvalParExpr.readVar (v := .ref 0) rfl)
        (EvalPath.cons (o := { kind := .unsync, fields := fun _ => .ref 2 }) rfl (EvalPath.nil (.ref 2)))
    have hev1 : EvalParExpr (fun _ => False) raceHeap0 (outerValEnv raceOuter) raceBranch1
        (heapWriteField raceHeap0 2 0 (.ref 1)) (.ok (.scalar 0))
        (Footprint.union
          (Footprint.union
            (Footprint.union Footprint.empty
              (Footprint.union (Footprint.readLoc 1) Footprint.empty))
            Footprint.empty)
          (Footprint.writeLoc 2)) := by
      refine EvalParExpr.writeFieldOk ?_ (EvalParExpr.readVar (v := .ref 1) rfl)
        (o := { kind := .unsync, fields := fun _ => .scalar 0 }) rfl rfl
      exact EvalParExpr.readPathOk
        (EvalParExpr.readVar (v := .ref 1) rfl)
        (EvalPath.cons (o := { kind := .unsync, fields := fun _ => .ref 2 }) rfl (EvalPath.nil (.ref 2)))
    refine ⟨_, _, _, _, hev0, hev1, 2, rfl, Or.inl ⟨Or.inr rfl, Or.inr (Or.inr rfl)⟩⟩

-- ============================================================================
-- 6. Arbitrary Binary Partition-Tree Associative Reduction (`ParallelSupport.reduceIndexed`)
-- ============================================================================

/-- Arbitrary-topology binary fork-join partition tree (`ParallelSupport.java:186-225`,
    `std/parallel.ba` `reduce` / `reduceRange`): leaves hold contiguous chunks (possibly empty),
    interior nodes combine left and right sub-results via `op`, and `seed` is applied once
    on the left at the root without requiring `seed` to be an identity element or `op` to commute. -/
inductive ReduceTree (α : Type) where
  | empty  : ReduceTree α
  | chunk  : List α → ReduceTree α
  | branch : ReduceTree α → ReduceTree α → ReduceTree α
  deriving Repr

def ReduceTree.flatten {α : Type} : ReduceTree α → List α
  | .empty      => []
  | .chunk xs   => xs
  | .branch l r => l.flatten ++ r.flatten

def reduceChunk {α : Type} (op : α → α → α) : List α → Option α
  | []      => none
  | x :: xs => some (xs.foldl op x)

def ReduceTree.eval {α : Type} (op : α → α → α) : ReduceTree α → Option α
  | .empty      => none
  | .chunk xs   => reduceChunk op xs
  | .branch l r =>
      match l.eval op, r.eval op with
      | none,    none    => none
      | some lv, none    => some lv
      | none,    some rv => some rv
      | some lv, some rv => some (op lv rv)

def ReduceTree.reduceWithSeed {α : Type} (op : α → α → α) (seed : α) (t : ReduceTree α) : α :=
  match t.eval op with
  | none     => seed
  | some acc => op seed acc

def Assoc {α : Type} (op : α → α → α) : Prop :=
  ∀ x y z : α, op (op x y) z = op x (op y z)

theorem foldl_assoc_seed {α : Type} {op : α → α → α} (hassoc : Assoc op) :
    ∀ (xs : List α) (a b : α), List.foldl op (op a b) xs = op a (List.foldl op b xs)
  | [], a, b => rfl
  | x :: xs, a, b => by
    simp only [List.foldl_cons]
    rw [hassoc a b x]
    exact foldl_assoc_seed hassoc xs a (op b x)

private theorem reduceTree_eval_spec {α : Type} {op : α → α → α} (hassoc : Assoc op)
    (t : ReduceTree α) :
    ∀ acc : α,
      (match t.eval op with
       | none   => acc
       | some v => op acc v) = List.foldl op acc t.flatten := by
  induction t with
  | empty =>
    intro acc; rfl
  | chunk xs =>
    intro acc
    cases xs with
    | nil => rfl
    | cons x rest =>
      simp only [ReduceTree.eval, reduceChunk, ReduceTree.flatten, List.foldl_cons]
      exact (foldl_assoc_seed hassoc rest acc x).symm
  | branch l r ihl ihr =>
    intro acc
    simp only [ReduceTree.eval, ReduceTree.flatten, List.foldl_append]
    rw [← ihl acc]
    cases hl : l.eval op with
    | none =>
      rw [← ihr acc]
      cases hr : r.eval op <;> rfl
    | some lv =>
      rw [← ihr (op acc lv)]
      cases hr : r.eval op with
      | none => rfl
      | some rv => exact (hassoc acc lv rv).symm

/-- Arbitrary Binary Partition-Tree Reduction Theorem:
    For ANY binary fork-join tree topology `t : ReduceTree α` (balanced, skewed, with arbitrary
    chunk sizes and empty leaves), associative parallel tree reduction with left-applied `seed`
    equals sequential `List.foldl op seed t.flatten` — requiring neither commutativity nor an
    identity element on `op`. -/
theorem arbitrary_tree_reduce_eq_foldl {α : Type} {op : α → α → α} (hassoc : Assoc op)
    (seed : α) (t : ReduceTree α) :
    t.reduceWithSeed op seed = List.foldl op seed t.flatten :=
  reduceTree_eval_spec hassoc t seed

/-- Schedule & Worker-Count Invariance Corollary:
    Any two binary fork-join partition trees `t1`, `t2` covering the same underlying sequence
    (`t1.flatten = t2.flatten`, e.g., 1-worker sequential vs 2-worker vs 64-worker adaptive split)
    yield identical results for every associative `op` and arbitrary `seed`. -/
theorem two_tree_topologies_agree {α : Type} {op : α → α → α} (hassoc : Assoc op)
    (seed : α) (t1 t2 : ReduceTree α) (hsame : t1.flatten = t2.flatten) :
    t1.reduceWithSeed op seed = t2.reduceWithSeed op seed := by
  rw [arbitrary_tree_reduce_eq_foldl hassoc seed t1,
      arbitrary_tree_reduce_eq_foldl hassoc seed t2,
      hsame]

/-- Flat chunk-list reduction (`parallelReduceChunks`) recovered as a special case of
    `ReduceTree` (right-nested tree of leaf chunks). -/
def ReduceTree.ofChunks {α : Type} : List (List α) → ReduceTree α
  | []          => .empty
  | ch :: rest  => .branch (.chunk ch) (ReduceTree.ofChunks rest)

private theorem ofChunks_flatten {α : Type} :
    ∀ chunks : List (List α), (ReduceTree.ofChunks chunks).flatten = chunks.flatten
  | []         => rfl
  | ch :: rest => by simp [ReduceTree.ofChunks, ReduceTree.flatten, ofChunks_flatten rest]

def parallelReduceChunks {α : Type} (op : α → α → α) (seed : α) (chunks : List (List α)) : α :=
  (ReduceTree.ofChunks chunks).reduceWithSeed op seed

theorem parallel_reduce_chunks_eq_foldl {α : Type} {op : α → α → α} (hassoc : Assoc op)
    (seed : α) (chunks : List (List α)) :
    parallelReduceChunks op seed chunks = List.foldl op seed chunks.flatten := by
  unfold parallelReduceChunks
  rw [arbitrary_tree_reduce_eq_foldl hassoc seed, ofChunks_flatten]

/-! ## Strided views (`BIP108-D10`)

`par.forEachSliceMut` and `par.forEachTileMut` give each worker a view of one array. The theorems
below show that no two of these views hold the same element, so the workers satisfy
`RegionDisjoint`. An index is a list of natural numbers, one for each axis. -/

/-- The place of element `idx` relative to the offset of a view with strides `strides`. -/
def stridedPlace : List Nat → List Nat → Nat
  | s :: ss, i :: is => i * s + stridedPlace ss is
  | _, _ => 0

/-- Index `idx` has one number for each axis, each below the extent of its axis. -/
def InExtents : List Nat → List Nat → Prop
  | [], [] => True
  | d :: ds, i :: is => i < d ∧ InExtents ds is
  | _, _ => False

/-- Positive strides where a step on an axis passes over all that the later axes reach. A new array
has such strides, as the next theorems show. -/
def NestedStrides : List Nat → List Nat → Prop
  | [], [] => True
  | s :: ss, _ :: ds =>
      0 < s ∧ (∀ idx, InExtents ds idx → stridedPlace ss idx < s) ∧ NestedStrides ss ds
  | _, _ => False

/-- The number of elements for some extents. -/
def extentProduct : List Nat → Nat
  | [] => 1
  | d :: ds => d * extentProduct ds

/-- The strides of an array: the last axis has its elements side by side. -/
def rowMajorStrides : List Nat → List Nat
  | [] => []
  | _ :: ds => extentProduct ds :: rowMajorStrides ds

/-- Every element of an array is inside its storage. -/
theorem rowMajor_place_lt : ∀ (dims idx : List Nat), InExtents dims idx →
    stridedPlace (rowMajorStrides dims) idx < extentProduct dims
  | [], [], _ => by simp [stridedPlace, rowMajorStrides, extentProduct]
  | [], _ :: _, h => by simp [InExtents] at h
  | _ :: _, [], h => by simp [InExtents] at h
  | d :: ds, i :: is, h => by
      obtain ⟨hi, hrest⟩ := h
      have ih := rowMajor_place_lt ds is hrest
      have hmul : (i + 1) * extentProduct ds ≤ d * extentProduct ds :=
        Nat.mul_le_mul_right _ hi
      rw [Nat.succ_mul] at hmul
      simp only [stridedPlace, rowMajorStrides, extentProduct]
      omega

/-- The strides of an array without an empty axis are nested. -/
theorem rowMajor_nested : ∀ (dims : List Nat), (∀ d ∈ dims, 0 < d) →
    NestedStrides (rowMajorStrides dims) dims ∧ 0 < extentProduct dims
  | [], _ => by simp [NestedStrides, rowMajorStrides, extentProduct]
  | d :: ds, h => by
      have ih := rowMajor_nested ds (fun x hx => h x (List.mem_cons_of_mem _ hx))
      have hd : 0 < d := h d (List.mem_cons_self ..)
      exact ⟨⟨ih.2, rowMajor_place_lt ds, ih.1⟩, Nat.mul_pos hd ih.2⟩

/-- Two indices of a view that name the same place are the same index. -/
def InjectiveView (strides dims : List Nat) : Prop :=
  ∀ a b, InExtents dims a → InExtents dims b →
    stridedPlace strides a = stridedPlace strides b → a = b

/-- Nested positive strides are injective. -/
theorem nested_injective : ∀ (strides dims : List Nat), NestedStrides strides dims →
    InjectiveView strides dims
  | [], [], _, a, b, ha, hb, _ => by
      cases a <;> cases b <;> simp_all [InExtents]
  | [], _ :: _, h, _, _, _, _, _ => by simp [NestedStrides] at h
  | _ :: _, [], h, _, _, _, _, _ => by simp [NestedStrides] at h
  | s :: ss, d :: ds, h, a, b, ha, hb, heq => by
      obtain ⟨hs, hinner, hnest⟩ := h
      cases a with
      | nil => simp [InExtents] at ha
      | cons i is =>
        cases b with
        | nil => simp [InExtents] at hb
        | cons j js =>
          have hi := hinner is ha.2
          have hj := hinner js hb.2
          simp only [stridedPlace] at heq
          have hij : i = j := by
            have h1 := congrArg (· / s) heq
            simp only [Nat.mul_comm _ s, Nat.mul_add_div hs, Nat.div_eq_of_lt hi,
              Nat.div_eq_of_lt hj, Nat.add_zero] at h1
            exact h1
          subst hij
          have hrest : stridedPlace ss is = stridedPlace ss js := by omega
          rw [nested_injective ss ds hnest is js ha.2 hb.2 hrest]

/-- Index `idx` is inside one half-open interval for each axis. -/
def InBox : List (Nat × Nat) → List Nat → Prop
  | [], [] => True
  | (lo, hi) :: bs, i :: is => lo ≤ i ∧ i < hi ∧ InBox bs is
  | _, _ => False

/-- On some axis, the intervals of two boxes have no number in common. -/
def BoxesApart : List (Nat × Nat) → List (Nat × Nat) → Prop
  | (lo1, hi1) :: bs1, (lo2, hi2) :: bs2 => hi1 ≤ lo2 ∨ hi2 ≤ lo1 ∨ BoxesApart bs1 bs2
  | _, _ => False

theorem boxesApart_no_common : ∀ (b1 b2 : List (Nat × Nat)) (idx : List Nat),
    BoxesApart b1 b2 → InBox b1 idx → ¬ InBox b2 idx
  | [], _, _, h, _, _ => by simp [BoxesApart] at h
  | _ :: _, [], _, h, _, _ => by simp [BoxesApart] at h
  | _ :: _, _ :: _, [], _, h1, _ => by simp [InBox] at h1
  | (lo1, hi1) :: bs1, (lo2, hi2) :: bs2, i :: is, h, h1, h2 => by
      obtain ⟨a1, a2, a3⟩ := h1
      obtain ⟨b1', b2', b3⟩ := h2
      rcases h with h | h | h
      · omega
      · omega
      · exact boxesApart_no_common bs1 bs2 is h a3 b3

/-- The places that the part of a view inside `box` can read or write. -/
def viewRegion (offset : Nat) (strides dims : List Nat) (box : List (Nat × Nat)) : Loc → Prop :=
  fun l => ∃ idx, InExtents dims idx ∧ InBox box idx ∧ l = offset + stridedPlace strides idx

/-- **Strided partitions do not overlap.** Two parts of an injective view whose intervals are apart
on some axis have no place in common. `par.forEachSliceMut` cuts axis 0 into intervals of one row;
`par.forEachTileMut` cuts axes 0 and 1. -/
theorem stridedPartition_disjoint {offset : Nat} {strides dims : List Nat}
    (hinj : InjectiveView strides dims) {b1 b2 : List (Nat × Nat)} (hapart : BoxesApart b1 b2) :
    RegionDisjoint (viewRegion offset strides dims b1) (viewRegion offset strides dims b2) := by
  rintro l ⟨⟨i, hi, hbi, hli⟩, ⟨j, hj, hbj, hlj⟩⟩
  have hij : i = j := hinj i j hi hj (Nat.add_left_cancel (hli.symm.trans hlj))
  subst hij
  exact boxesApart_no_common b1 b2 i hapart hbi hbj

/-- The case of an array: its strides are row-major, so any two of its parts that are apart on some
axis do not overlap. -/
theorem arrayPartition_disjoint {offset : Nat} {dims : List Nat} (hpos : ∀ d ∈ dims, 0 < d)
    {b1 b2 : List (Nat × Nat)} (hapart : BoxesApart b1 b2) :
    RegionDisjoint (viewRegion offset (rowMajorStrides dims) dims b1)
      (viewRegion offset (rowMajorStrides dims) dims b2) :=
  stridedPartition_disjoint (nested_injective _ _ (rowMajor_nested dims hpos).1) hapart

/-- Taking a part of an axis with a step keeps a view injective: index `i` of the part is index
`start + i * step` of the whole. -/
theorem steppedAxis_injective {s step start d n : Nat} {ss ds : List Nat} (hstep : 0 < step)
    (hinj : InjectiveView (s :: ss) (d :: ds)) (hfit : ∀ i < n, start + i * step < d) :
    InjectiveView (s * step :: ss) (n :: ds) := by
  intro a b ha hb heq
  cases a with
  | nil => simp [InExtents] at ha
  | cons i is =>
    cases b with
    | nil => simp [InExtents] at hb
    | cons j js =>
      have e : ∀ k, (start + k * step) * s = start * s + k * (s * step) := by
        intro k; rw [Nat.add_mul, Nat.mul_assoc, Nat.mul_comm step s]
      have h := hinj ((start + i * step) :: is) ((start + j * step) :: js)
        ⟨hfit i ha.1, ha.2⟩ ⟨hfit j hb.1, hb.2⟩
        (by simp only [stridedPlace, e] at heq ⊢; omega)
      obtain ⟨h1, h2⟩ := List.cons.inj h
      have h3 : i * step = j * step := by omega
      rw [Nat.eq_of_mul_eq_mul_right hstep h3, h2]

end BabbleFormal
