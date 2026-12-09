/-
  BabbleFormal.Featherweight.Syntax
  Featherweight Babble, step 1 (`BIP046-P3`): a small-step heap calculus for type safety.

  Types are `int`, `bool`, `exn`, functions, `ref T` (the cell a Babble `var` elaborates to, so
  closures share captured cells) and nominal classes over a class table whose fields are `def`
  (immutable) or `var`. Terms are variables, literals, store locations, `int` arithmetic with
  Java's wrapping and a floored `//` that throws on zero, comparisons, `if`, single-parameter
  functions, `def x = v; body`, cells, `new C(args)`, field reads and writes, `throw` and
  `try`/`catch`.

  Step 2.1 adds two of `BIP053`'s reference capabilities to classes: `const shared` (deeply
  immutable) and `mut shared` (an aliased mutable reference). An object's capability is fixed when
  it is allocated, and a field read through a `const shared` base reads as `const shared`.
-/
import BabbleFormal.Core.Num

namespace BabbleFormal.Featherweight

abbrev ClassId := Nat
abbrev Loc := Nat

/-- The `BIP053` capabilities of step 2.1: `const shared` references reach only deeply immutable
objects, `mut shared` references may write. -/
inductive Cap where
  | constShared
  | mutShared
  deriving DecidableEq, Repr, Inhabited

inductive Ty where
  | int
  | bool
  /-- The type of thrown values. -/
  | exn
  | fn (a r : Ty)
  /-- A mutable cell holding a `T`: what a `var` of type `T` elaborates to. -/
  | ref (t : Ty)
  /-- A reference with capability `q` to an instance of a class of the class table. -/
  | cls (q : Cap) (c : ClassId)
  deriving DecidableEq, Repr, Inhabited

/-- The type a value of type `t` has when read through a `const shared` base: class references
become `const shared` (`BIP053` §4.4). -/
def Ty.frozen : Ty → Ty
  | .cls _ c => .cls .constShared c
  | t => t

/-- Viewpoint adaptation: the type of a field of type `t` read through a base of capability `q`. -/
def Cap.adapt : Cap → Ty → Ty
  | .constShared, t => t.frozen
  | .mutShared, t => t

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

def Exprs.subst : Exprs → String → Expr → Exprs
  | .nil, _, _ => .nil
  | .cons e es, x, v => .cons (e.subst x v) (es.subst x v)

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

/-- Heap objects: a cell, or an instance with its field values. -/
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

end BabbleFormal.Featherweight
