/-
  BabbleFormal.Featherweight.Syntax
  Featherweight Babble (`BIP046-I3`): a small-step heap calculus for type safety and for
  `BIP053`'s reference capabilities.

  Types are `int`, `bool`, `long`, `double`, `string`, `exn`, functions, `ref T` (the cell a
  Babble `var` elaborates to, so closures share captured cells) and nominal classes over a class
  table whose fields are `def` (immutable) or `var`. Terms are variables, literals, store
  locations, Babble's binary operators on scalars (computed by Babble Core's `binOp`: wrapping
  integers, IEEE doubles, string concatenation, and a floored `//` that throws on zero), `if`,
  single-parameter functions, `def x = v; body`, cells, `new C(args)`, field reads and writes,
  `throw` and `try`/`catch`.

  Class and function types carry a `BIP053` capability: `const shared`, `mut shared`,
  `const borrowed` or `mut unique`. `view e` is the transfer to `const borrowed` (and from
  `mut unique` to `const shared`) that Babble applies implicitly. `freeze e` runs `e` as a region
  in which `mut unique` objects are built, and returns its result as `const shared`;
  `freezing n e` is the region at run time, `n` being the first location it may allocate.
  `freezeObj e` is Babble's `freeze(x)` on an existing `mut shared` graph: `Run` performs
  it only when the graph passes `AliasHeap`'s deep-uniqueness criterion, which it checks against
  the rest of the program, and throws otherwise.
-/
import BabbleFormal.Core.Value

namespace BabbleFormal.Featherweight

abbrev ClassId := Nat
abbrev Loc := Nat

/-- `BIP053` capabilities. `const shared` references reach only deeply immutable objects,
`mut shared` references may write, `const borrowed` references are read-only views of either, and
`mut unique` references write the objects a `freeze` region is building. -/
inductive Cap where
  | constShared
  | mutShared
  | constBorrowed
  | mutUnique
  deriving DecidableEq, Repr, Inhabited

/-- The scalar types beyond `int` and `bool`. -/
inductive Prim where
  | long | double | string
  deriving DecidableEq, Repr, Inhabited

/-- The literals of `Prim`. -/
inductive Lit where
  | long (n : Int)
  | double (f : Float)
  | str (s : String)
  deriving Inhabited

inductive Ty where
  | int
  | bool
  | prim (p : Prim)
  /-- The type of thrown values. -/
  | exn
  /-- A closure with capability `q`. -/
  | fn (q : Cap) (a r : Ty)
  /-- A mutable cell holding a `T`: what a `var` of type `T` elaborates to. -/
  | ref (t : Ty)
  /-- A read-only view of a cell whose contents are some subtype of `T`: covariant, like
  Babble's `const borrowed` containers (`BIP044` Bridge 3). -/
  | rref (t : Ty)
  /-- A reference with capability `q` to an instance of a class of the class table. -/
  | cls (q : Cap) (c : ClassId)
  deriving DecidableEq, Repr, Inhabited

/-- The type a value of type `t` has in a deeply immutable graph: references and closures become
`const shared`. -/
def Ty.frozen : Ty → Ty
  | .cls _ c => .cls .constShared c
  | .fn _ a r => .fn .constShared a r
  | t => t

/-- The read-only view of a type: references and closures that are not `const shared` become
`const borrowed`. -/
def Ty.view : Ty → Ty
  | .cls .constShared c => .cls .constShared c
  | .cls _ c => .cls .constBorrowed c
  | .fn .constShared a r => .fn .constShared a r
  | .fn _ a r => .fn .constBorrowed a r
  | t => t

/-- Viewpoint adaptation (`BIP053` §4.4): the type of a field of type `t` read through a base of
capability `q`. The fields of an object being built by `freeze` already hold deeply immutable
values, so they read as through a `const shared` base. -/
def Cap.adapt : Cap → Ty → Ty
  | .constShared, t => t.frozen
  | .mutShared, t => t
  | .constBorrowed, t => t.view
  | .mutUnique, t => t.frozen

/-- Deeply immutable types: scalars, `const shared` references and `const shared` closures. -/
def Ty.isImm : Ty → Bool
  | .int => true
  | .bool => true
  | .prim _ => true
  | .exn => true
  | .cls .constShared _ => true
  | .fn .constShared _ _ => true
  | _ => false

/-- `mut unique` references, which never leave their `freeze` region. -/
def Ty.isMu : Ty → Bool
  | .cls .mutUnique _ => true
  | _ => false

/-- A field of a class: its type, and whether it is a `var` (assignable). -/
structure Field where
  ty : Ty
  mutable : Bool
  deriving DecidableEq, Repr

/-- The classes of a program: each class's fields, by index. -/
abbrev ClassTable := ClassId → Option (List Field)

/-- Babble's binary operators, which Featherweight Babble evaluates as Babble Core does. -/
abbrev BinOp := BabbleFormal.Core.BinOp

/-- The kinds of scalars, on which the binary operators are typed. -/
inductive SK where
  | bool | int | long | double | string
  deriving DecidableEq, Repr

def SK.ty : SK → Ty
  | .bool => .bool
  | .int => .int
  | .long => .prim .long
  | .double => .prim .double
  | .string => .prim .string

def Ty.sk? : Ty → Option SK
  | .bool => some .bool
  | .int => some .int
  | .prim .long => some .long
  | .prim .double => some .double
  | .prim .string => some .string
  | _ => none

/-- Numeric kinds by rank: `int`, `long`, `double`. -/
def SK.rank? : SK → Option Nat
  | .int => some 0
  | .long => some 1
  | .double => some 2
  | _ => none

def SK.ofRank : Nat → SK
  | 0 => .int
  | 1 => .long
  | _ => .double

/-- The kind of `a op b` on scalars of kinds `a` and `b`, as `Operators` types it: numbers
widen to the larger kind, `/` is `double`, integral operators take integers, `string + x`
concatenates, `==` compares any scalars, and `<` & co. numbers, strings or booleans. -/
def BinOp.sigK (op : BinOp) (a b : SK) : Option SK :=
  let num : Option SK := match a.rank?, b.rank? with
    | some m, some n => some (.ofRank (max m n))
    | _, _ => none
  let integral : Option SK := match a.rank?, b.rank? with
    | some m, some n => if m ≤ 1 ∧ n ≤ 1 then some (.ofRank (max m n)) else none
    | _, _ => none
  match op with
  | .add => if a = .string then some .string else num
  | .sub | .mul => num
  | .div => num.map fun _ => .double
  | .floorDiv | .mod => integral
  | .shl | .shr | .ushr => integral.map fun _ => a
  | .bitAnd | .bitOr | .bitXor => if a = .bool ∧ b = .bool then some .bool else integral
  | .eq | .ne => some .bool
  | .lt | .le | .gt | .ge =>
    if num.isSome ∨ (a = b ∧ (a = .string ∨ a = .bool)) then some .bool else none

/-- The type of `a op b` on operands of types `a` and `b`. -/
def BinOp.sig (op : BinOp) (a b : Ty) : Option Ty :=
  match a.sk?, b.sk? with
  | some x, some y => (op.sigK x y).map SK.ty
  | _, _ => none

mutual

inductive Expr where
  | var (x : String)
  | int (n : Int)
  | bool (b : Bool)
  /-- A `long`, `double` or `string` literal. -/
  | lit (c : Lit)
  /-- A thrown value, with a code. -/
  | exn (code : Int)
  /-- A store location: a cell or an object. -/
  | loc (l : Loc)
  | bin (op : BinOp) (a b : Expr)
  | ite (c t e : Expr)
  | lam (x : String) (a : Ty) (body : Expr)
  | app (f a : Expr)
  /-- `def x = v; body`. -/
  | letE (x : String) (v body : Expr)
  /-- Allocate a cell. -/
  | ref (e : Expr)
  | deref (e : Expr)
  | assign (r v : Expr)
  /-- Allocate an instance with capability `q`. -/
  | new (q : Cap) (c : ClassId) (args : Exprs)
  | get (e : Expr) (i : Nat)
  | set (e : Expr) (i : Nat) (v : Expr)
  | throw (e : Expr)
  /-- `try body catch x then handler`. -/
  | tryE (body : Expr) (x : String) (handler : Expr)
  /-- A transfer to a weaker capability, which Babble applies implicitly. -/
  | view (e : Expr)
  /-- Build a `mut unique` graph and return it as `const shared`. -/
  | freeze (e : Expr)
  /-- A `freeze` in progress, whose region starts at location `n`. -/
  | freezing (n : Loc) (e : Expr)
  /-- Freeze the existing `mut shared` graph of `e` in place (`freeze(x)`). -/
  | freezeObj (e : Expr)
  deriving Inhabited

/-- Argument lists. -/
inductive Exprs where
  | nil
  | cons (e : Expr) (es : Exprs)
  deriving Inhabited

end

def Exprs.append : Exprs → Exprs → Exprs
  | .nil, ys => ys
  | .cons e es, ys => .cons e (es.append ys)

def Exprs.toList : Exprs → List Expr
  | .nil => []
  | .cons e es => e :: es.toList

mutual

/-- `e.subst x v` is `[x := v] e`. Only closed values are substituted, so no capture can
occur. -/
def Expr.subst : Expr → String → Expr → Expr
  | .var y, x, v => if y = x then v else .var y
  | .int n, _, _ => .int n
  | .bool b, _, _ => .bool b
  | .lit c, _, _ => .lit c
  | .exn c, _, _ => .exn c
  | .loc l, _, _ => .loc l
  | .bin op a b, x, v => .bin op (a.subst x v) (b.subst x v)
  | .ite c t e, x, v => .ite (c.subst x v) (t.subst x v) (e.subst x v)
  | .lam y a b, x, v => if y = x then .lam y a b else .lam y a (b.subst x v)
  | .app f a, x, v => .app (f.subst x v) (a.subst x v)
  | .letE y e b, x, v => .letE y (e.subst x v) (if y = x then b else b.subst x v)
  | .ref e, x, v => .ref (e.subst x v)
  | .deref e, x, v => .deref (e.subst x v)
  | .assign r e, x, v => .assign (r.subst x v) (e.subst x v)
  | .new q c args, x, v => .new q c (args.subst x v)
  | .get e i, x, v => .get (e.subst x v) i
  | .set e i w, x, v => .set (e.subst x v) i (w.subst x v)
  | .throw e, x, v => .throw (e.subst x v)
  | .tryE b y h, x, v => .tryE (b.subst x v) y (if y = x then h else h.subst x v)
  | .view e, x, v => .view (e.subst x v)
  | .freeze e, x, v => .freeze (e.subst x v)
  | .freezing n e, x, v => .freezing n (e.subst x v)
  | .freezeObj e, x, v => .freezeObj (e.subst x v)

def Exprs.subst : Exprs → String → Expr → Exprs
  | .nil, _, _ => .nil
  | .cons e es, x, v => .cons (e.subst x v) (es.subst x v)

end

mutual

/-- The locations a term mentions, including those a closure has captured. -/
def Expr.locs : Expr → List Loc
  | .var _ => []
  | .int _ => []
  | .bool _ => []
  | .lit _ => []
  | .exn _ => []
  | .loc l => [l]
  | .bin _ a b => a.locs ++ b.locs
  | .ite c t e => c.locs ++ t.locs ++ e.locs
  | .lam _ _ b => b.locs
  | .app f a => f.locs ++ a.locs
  | .letE _ v b => v.locs ++ b.locs
  | .ref e => e.locs
  | .deref e => e.locs
  | .assign r v => r.locs ++ v.locs
  | .new _ _ args => args.locs
  | .get e _ => e.locs
  | .set e _ v => e.locs ++ v.locs
  | .throw e => e.locs
  | .tryE b _ h => b.locs ++ h.locs
  | .view e => e.locs
  | .freeze e => e.locs
  | .freezing _ e => e.locs
  | .freezeObj e => e.locs

def Exprs.locs : Exprs → List Loc
  | .nil => []
  | .cons e es => e.locs ++ es.locs

end

mutual

/-- The regions of the `freeze`s in progress in a term. -/
def Expr.freezes : Expr → List Loc
  | .var _ => []
  | .int _ => []
  | .bool _ => []
  | .lit _ => []
  | .exn _ => []
  | .loc _ => []
  | .bin _ a b => a.freezes ++ b.freezes
  | .ite c t e => c.freezes ++ t.freezes ++ e.freezes
  | .lam _ _ b => b.freezes
  | .app f a => f.freezes ++ a.freezes
  | .letE _ v b => v.freezes ++ b.freezes
  | .ref e => e.freezes
  | .deref e => e.freezes
  | .assign r v => r.freezes ++ v.freezes
  | .new _ _ args => args.freezes
  | .get e _ => e.freezes
  | .set e _ v => e.freezes ++ v.freezes
  | .throw e => e.freezes
  | .tryE b _ h => b.freezes ++ h.freezes
  | .view e => e.freezes
  | .freeze e => e.freezes
  | .freezing n e => n :: e.freezes
  | .freezeObj e => e.freezes

def Exprs.freezes : Exprs → List Loc
  | .nil => []
  | .cons e es => e.freezes ++ es.freezes

end

/-- Values: literals, locations and functions. -/
inductive Value : Expr → Prop where
  | int : Value (.int n)
  | bool : Value (.bool b)
  | lit : Value (.lit c)
  | exn : Value (.exn c)
  | loc : Value (.loc l)
  | lam : Value (.lam x a b)

inductive Values : Exprs → Prop where
  | nil : Values .nil
  | cons : Value e → Values es → Values (.cons e es)

def Lit.ty : Lit → Ty
  | .long _ => .prim .long
  | .double _ => .prim .double
  | .str _ => .prim .string

/-- A scalar literal as the Babble Core value it denotes. -/
def Expr.scalar? : Expr → Option BabbleFormal.Core.Value
  | .int n => some (.int n)
  | .bool b => some (.bool b)
  | .lit (.long n) => some (.long n)
  | .lit (.double f) => some (.double f)
  | .lit (.str s) => some (.str s)
  | _ => none

/-- A scalar Babble Core value as a literal. -/
def Expr.ofScalar? : BabbleFormal.Core.Value → Option Expr
  | .int n => some (.int n)
  | .bool b => some (.bool b)
  | .long n => some (.lit (.long n))
  | .double f => some (.lit (.double f))
  | .str s => some (.lit (.str s))
  | _ => none

/-- The kind of a scalar Babble Core value. -/
def scalarKind? : BabbleFormal.Core.Value → Option SK
  | .int _ => some .int
  | .bool _ => some .bool
  | .long _ => some .long
  | .double _ => some .double
  | .str _ => some .string
  | _ => none

def Expr.isValue : Expr → Bool
  | .int _ | .bool _ | .lit _ | .exn _ | .loc _ | .lam .. => true
  | _ => false

theorem Expr.isValue_iff {e : Expr} : e.isValue = true ↔ Value e := by
  constructor
  · intro h
    cases e <;> simp [Expr.isValue] at h
    all_goals first | exact .int | exact .bool | exact .lit | exact .exn | exact .loc | exact .lam
  · intro h; cases h <;> rfl

/-- The `null` of a translated program (`FromCore`): the exception value of code `-1`. -/
def Expr.isNull : Expr → Bool
  | .exn c => c = -1
  | _ => false

/-- Whether two values, one of them `null`, are equal: only `null` equals `null`. It reads no
store, so comparing a reference with `null` tells nothing of the object. -/
def nullEq? (a b : Expr) : Option Bool :=
  if a.isValue && b.isValue && (a.isNull || b.isNull) then some (a.isNull && b.isNull) else none

/-- `a op b` on two scalar literals, computed by Babble Core's `binOp`: its only exception,
`ArithmeticException: / by zero`, is thrown as code 0. Any value compares with
`null`, outside the type system: `sig` types only scalars. -/
def BinOp.apply (op : BinOp) (a b : Expr) : Option Expr :=
  match a.scalar?, b.scalar? with
  | some x, some y =>
    match BabbleFormal.Core.binOp op x y with
    | .ok v => Expr.ofScalar? v
    | .error (.exn _) => some (.throw (.exn 0))
    | .error _ => none
  | _, _ => match op with
    | .eq => (nullEq? a b).map .bool
    | .ne => (nullEq? a b).map fun r => .bool !r
    | _ => none

/-- An evaluation frame: a term with one hole, evaluated left to right. -/
inductive Frame where
  | binL (op : BinOp) (b : Expr)
  | binR (op : BinOp) (a : Expr)
  | ite (t e : Expr)
  | appL (a : Expr)
  | appR (f : Expr)
  | letE (x : String) (body : Expr)
  | ref
  | deref
  | assignL (v : Expr)
  | assignR (r : Expr)
  | new (q : Cap) (c : ClassId) (vs es : Exprs)
  | get (i : Nat)
  | setL (i : Nat) (v : Expr)
  | setR (r : Expr) (i : Nat)
  | throw
  | view
  | freezeObj

def Frame.plug : Frame → Expr → Expr
  | .binL op b, e => .bin op e b
  | .binR op a, e => .bin op a e
  | .ite t f, e => .ite e t f
  | .appL a, e => .app e a
  | .appR f, e => .app f e
  | .letE x b, e => .letE x e b
  | .ref, e => .ref e
  | .deref, e => .deref e
  | .assignL v, e => .assign e v
  | .assignR r, e => .assign r e
  | .new q c vs es, e => .new q c (vs.append (.cons e es))
  | .get i, e => .get e i
  | .setL i v, e => .set e i v
  | .setR r i, e => .set r i e
  | .throw, e => .throw e
  | .view, e => .view e
  | .freezeObj, e => .freezeObj e

/-- Frames whose evaluated operands are values (left-to-right evaluation). -/
inductive Frame.Ok : Frame → Prop where
  | binL : Frame.Ok (.binL op b)
  | binR : Value a → Frame.Ok (.binR op a)
  | ite : Frame.Ok (.ite t e)
  | appL : Frame.Ok (.appL a)
  | appR : Value f → Frame.Ok (.appR f)
  | letE : Frame.Ok (.letE x b)
  | ref : Frame.Ok .ref
  | deref : Frame.Ok .deref
  | assignL : Frame.Ok (.assignL v)
  | assignR : Value r → Frame.Ok (.assignR r)
  | new : Values vs → Frame.Ok (.new q c vs es)
  | get : Frame.Ok (.get i)
  | setL : Frame.Ok (.setL i v)
  | setR : Value r → Frame.Ok (.setR r i)
  | throw : Frame.Ok .throw
  | view : Frame.Ok .view
  | freezeObj : Frame.Ok .freezeObj

/-- Heap objects: a cell, or an instance with its field values and its capability. The
capability is ghost state, erased at run time: only `freeze`'s deep-uniqueness check reads it,
to skip subgraphs that are already frozen, as `AliasHeap` does. -/
inductive HObj where
  | cell (v : Expr)
  | obj (q : Cap) (c : ClassId) (fields : List Expr)

/-- The capability an allocation records: the objects of a `freeze` region are `const shared`
from the start. -/
def Cap.stored : Cap → Cap
  | .mutUnique => .constShared
  | q => q

/-- The object once frozen. -/
def HObj.freeze : HObj → HObj
  | .obj _ c vs => .obj .constShared c vs
  | o => o

abbrev Heap := List HObj

/-- The small-step semantics `μ, e → μ', e'`. -/
inductive Step : Heap → Expr → Heap → Expr → Prop where
  | frame : Frame.Ok F → Step μ e μ' e' → Step μ (F.plug e) μ' (F.plug e')
  /-- An exception escapes every frame. -/
  | raise : Frame.Ok F → Value v → Step μ (F.plug (.throw v)) μ (.throw v)
  | bin : op.apply a b = some r → Step μ (.bin op a b) μ r
  | iteTrue : Step μ (.ite (.bool true) t e) μ t
  | iteFalse : Step μ (.ite (.bool false) t e) μ e
  | app : Value v → Step μ (.app (.lam x a b) v) μ (b.subst x v)
  | letE : Value v → Step μ (.letE x v b) μ (b.subst x v)
  | ref : Value v → Step μ (.ref v) (μ ++ [.cell v]) (.loc μ.length)
  | deref : μ[l]? = some (.cell v) → Step μ (.deref (.loc l)) μ v
  | assign : Value v → μ[l]? = some (.cell w) →
      Step μ (.assign (.loc l) v) (μ.set l (.cell v)) v
  | new : Values vs → Step μ (.new q c vs) (μ ++ [.obj q.stored c vs.toList]) (.loc μ.length)
  | get : μ[l]? = some (.obj q c fs) → fs[i]? = some v → Step μ (.get (.loc l) i) μ v
  | set : Value v → μ[l]? = some (.obj q c fs) → i < fs.length →
      Step μ (.set (.loc l) i v) (μ.set l (.obj q c (fs.set i v))) v
  | tryVal : Value v → Step μ (.tryE v x h) μ v
  | tryThrow : Value v → Step μ (.tryE (.throw v) x h) μ (h.subst x v)
  | tryStep : Step μ e μ' e' → Step μ (.tryE e x h) μ' (.tryE e' x h)
  | view : Value v → Step μ (.view v) μ v
  /-- A `freeze` opens a region at the next free location. Freezing costs nothing at run time:
  the heap is not touched. -/
  | freeze : Step μ (.freeze e) μ (.freezing μ.length e)
  | freezingStep : Step μ e μ' e' → Step μ (.freezing n e) μ' (.freezing n e')
  | freezingVal : Value v → Step μ (.freezing n v) μ v
  | freezingThrow : Value v → Step μ (.freezing n (.throw v)) μ (.throw v)

/-! ### Freezing an existing graph -/

/-- `l` points to `l'`: the object or cell at `l` holds a value that mentions `l'`. -/
inductive PointsTo (μ : Heap) : Loc → Loc → Prop where
  | field : μ[l]? = some (.obj q c vs) → v ∈ vs → l' ∈ v.locs → PointsTo μ l l'
  | cell : μ[l]? = some (.cell v) → l' ∈ v.locs → PointsTo μ l l'

/-- `l'` is in the object graph of `l`. -/
inductive Reaches (μ : Heap) : Loc → Loc → Prop where
  | refl : Reaches μ l l
  | tail : Reaches μ l l₁ → PointsTo μ l₁ l' → Reaches μ l l'

/-- The mutable part of the graph of `l`: the `mut shared` objects it reaches. -/
def MutGraph (μ : Heap) (l l' : Loc) : Prop :=
  Reaches μ l l' ∧ ∃ c vs, μ[l']? = some (.obj .mutShared c vs)

/-- `AliasHeap.isDeeplyUnique` (`BIP053` §4.5), checked at run time: no location `K` of the rest
of the program (a live binding, a captured variable, a pending operand) mentions the mutable part
of `l`'s graph, and nothing outside that part points into it. Frozen subgraphs may be shared. -/
def DeeplyUnique (μ : Heap) (K : List Loc) (l : Loc) : Prop :=
  ∀ l', MutGraph μ l l' → l' ∉ K ∧ ∀ l'', PointsTo μ l'' l' → MutGraph μ l l''

/-- `μ'` is `μ` with the objects at the locations `P` frozen. -/
def FreezeHeap (μ : Heap) (P : Loc → Prop) (μ' : Heap) : Prop :=
  μ'.length = μ.length ∧
    ∀ l, (P l → μ'[l]? = (μ[l]?).map HObj.freeze) ∧ (¬ P l → μ'[l]? = μ[l]?)

/-- Evaluation contexts: a term with a hole in evaluation position. -/
inductive ECtx where
  | hole
  | frame (F : Frame) (E : ECtx)
  | tryE (E : ECtx) (x : String) (h : Expr)
  | freezing (n : Loc) (E : ECtx)

def ECtx.plug : ECtx → Expr → Expr
  | .hole, e => e
  | .frame F E, e => F.plug (E.plug e)
  | .tryE E x h, e => .tryE (E.plug e) x h
  | .freezing n E, e => .freezing n (E.plug e)

inductive ECtx.Ok : ECtx → Prop where
  | hole : ECtx.Ok .hole
  | frame : Frame.Ok F → ECtx.Ok E → ECtx.Ok (.frame F E)
  | tryE : ECtx.Ok E → ECtx.Ok (.tryE E x h)
  | freezing : ECtx.Ok E → ECtx.Ok (.freezing n E)

/-- The locations the rest of the program mentions. -/
def ECtx.locs (E : ECtx) : List Loc := (E.plug (.int 0)).locs

/-- The exception a `freeze` throws when its graph is not deeply unique. -/
def freezeError : Nat := 1

/-- The semantics with `freeze(x)`: a step, or a freeze in evaluation position. A freeze
checks the deep-uniqueness criterion against the rest of the program and freezes the mutable part
of the graph in place (a no-op at run time but for ghost capabilities), or throws. -/
inductive Run : Heap → Expr → Heap → Expr → Prop where
  | step : Step μ e μ' e' → Run μ e μ' e'
  | freeze : ECtx.Ok E → DeeplyUnique μ E.locs l → FreezeHeap μ (MutGraph μ l) μ' →
      Run μ (E.plug (.freezeObj (.loc l))) μ' (E.plug (.loc l))
  | freezeFail : ECtx.Ok E → ¬ DeeplyUnique μ E.locs l →
      Run μ (E.plug (.freezeObj (.loc l))) μ (E.plug (.throw (.exn freezeError)))

/-- The reflexive-transitive closure of `Run`. -/
inductive Runs : Heap → Expr → Heap → Expr → Prop where
  | refl : Runs μ e μ e
  | step : Run μ e μ₁ e₁ → Runs μ₁ e₁ μ' e' → Runs μ e μ' e'

end BabbleFormal.Featherweight
