/-
  BabbleFormal.Featherweight.Syntax
  Featherweight Babble (`BIP046-P3`): a small-step heap calculus for type safety and for
  `BIP053`'s reference capabilities.

  Types are `int`, `bool`, `exn`, functions, `ref T` (the cell a Babble `var` elaborates to, so
  closures share captured cells) and nominal classes over a class table whose fields are `def`
  (immutable) or `var`. Terms are variables, literals, store locations, `int` arithmetic with
  Java's wrapping and a floored `//` that throws on zero, comparisons, `if`, single-parameter
  functions, `def x = v; body`, cells, `new C(args)`, field reads and writes, `throw` and
  `try`/`catch`.

  Class and function types carry a `BIP053` capability: `const shared`, `mut shared`,
  `const borrowed` or `mut unique`. `view e` is the transfer to `const borrowed` (and from
  `mut unique` to `const shared`) that Babble applies implicitly. `freeze e` runs `e` as a region
  in which `mut unique` objects are built, and returns its result as `const shared`;
  `freezing n e` is the region at run time, `n` being the first location it may allocate.
-/
import BabbleFormal.Core.Num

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

inductive Ty where
  | int
  | bool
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

inductive BinOp where
  | add | sub | mul | floorDiv | lt | eq
  deriving DecidableEq, Repr

/-- The type an operator on two `int`s returns. -/
def BinOp.result : BinOp → Ty
  | .lt | .eq => .bool
  | _ => .int

mutual

inductive Expr where
  | var (x : String)
  | int (n : Int)
  | bool (b : Bool)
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

def Exprs.freezes : Exprs → List Loc
  | .nil => []
  | .cons e es => e.freezes ++ es.freezes

end

/-- Values: literals, locations and functions. -/
inductive Value : Expr → Prop where
  | int : Value (.int n)
  | bool : Value (.bool b)
  | exn : Value (.exn c)
  | loc : Value (.loc l)
  | lam : Value (.lam x a b)

inductive Values : Exprs → Prop where
  | nil : Values .nil
  | cons : Value e → Values es → Values (.cons e es)

open BabbleFormal.Core in
/-- `a op b` on two `int`s: `int` arithmetic wraps as Java's does, and `//` by zero throws. -/
def BinOp.eval : BinOp → Int → Int → Expr
  | .add, a, b => .int (Int'.add .i32 a b)
  | .sub, a, b => .int (Int'.sub .i32 a b)
  | .mul, a, b => .int (Int'.mul .i32 a b)
  | .floorDiv, a, b =>
    match Int'.floorDiv .i32 a b with
    | some r => .int r
    | none => .throw (.exn 0)
  | .lt, a, b => .bool (decide (a < b))
  | .eq, a, b => .bool (decide (a = b))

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

/-- Heap objects: a cell, or an instance with its field values. Capabilities are static: the
heap does not record them. -/
inductive HObj where
  | cell (v : Expr)
  | obj (c : ClassId) (fields : List Expr)

abbrev Heap := List HObj

/-- The small-step semantics `μ, e → μ', e'`. -/
inductive Step : Heap → Expr → Heap → Expr → Prop where
  | frame : Frame.Ok F → Step μ e μ' e' → Step μ (F.plug e) μ' (F.plug e')
  /-- An exception escapes every frame. -/
  | raise : Frame.Ok F → Value v → Step μ (F.plug (.throw v)) μ (.throw v)
  | bin : Step μ (.bin op (.int a) (.int b)) μ (op.eval a b)
  | iteTrue : Step μ (.ite (.bool true) t e) μ t
  | iteFalse : Step μ (.ite (.bool false) t e) μ e
  | app : Value v → Step μ (.app (.lam x a b) v) μ (b.subst x v)
  | letE : Value v → Step μ (.letE x v b) μ (b.subst x v)
  | ref : Value v → Step μ (.ref v) (μ ++ [.cell v]) (.loc μ.length)
  | deref : μ[l]? = some (.cell v) → Step μ (.deref (.loc l)) μ v
  | assign : Value v → μ[l]? = some (.cell w) →
      Step μ (.assign (.loc l) v) (μ.set l (.cell v)) v
  | new : Values vs → Step μ (.new q c vs) (μ ++ [.obj c vs.toList]) (.loc μ.length)
  | get : μ[l]? = some (.obj c fs) → fs[i]? = some v → Step μ (.get (.loc l) i) μ v
  | set : Value v → μ[l]? = some (.obj c fs) → i < fs.length →
      Step μ (.set (.loc l) i v) (μ.set l (.obj c (fs.set i v))) v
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

end BabbleFormal.Featherweight
