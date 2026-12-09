/-
  BabbleFormal.Core.Syntax
  Abstract syntax of Babble Core: the expression-oriented subset of `Babble.g4` that the Lean
  reference interpreter executes (`BIP046-P3`).

  Babble Core keeps the dynamic semantics of the full language on its scalar and functional
  fragment: `int`/`long`/`double`/`bool`/`string`/`null` values, `def`/`var` block scoping with
  hoisted declarations, assignment and compound assignment, every scalar operator, `if`/`while`/
  `for` over ranges, `break`/`continue`/`return`, first-class closures with `recurse`, positional,
  named and default arguments, and `throw`/`try`/`catch`/`finally`. Type annotations are kept only
  where they change run-time values (numeric widening, `BIP008`); the static checks of the Java
  front end are assumed to have accepted the program.
-/

namespace BabbleFormal.Core

/-- The scalar types whose annotations widen values at run time (`int → long → double`). -/
inductive Ty where
  | int
  | long
  | double
  | bool
  | string
  /-- `exception`, the type of `exception(...)` values. -/
  | exception
  /-- Any other type: annotations of this kind never convert values. -/
  | other (name : String)
  deriving Repr, Inhabited, BEq

/-- Literals. Integer literals are kept unbounded: the analysis rejects one outside `int`. -/
inductive Lit where
  | null
  | bool (b : Bool)
  | int (n : Int)
  | long (n : Int)
  | double (f : Float)
  | str (s : String)
  deriving Repr, Inhabited

/-- Binary operators of `nonOrExpr` and `|`. -/
inductive BinOp where
  | add | sub | mul | div | floorDiv | mod
  | shl | shr | ushr
  | bitAnd | bitOr | bitXor
  | lt | le | eq | ne | ge | gt
  deriving Repr, Inhabited, BEq, DecidableEq

/-- Prefix operators: `-`, `~` and `not`. -/
inductive UnOp where
  | neg | bitNot | not
  deriving Repr, Inhabited, BEq, DecidableEq

/-- Where a call is written: the line and the source text of each argument (`ParseTree.getText`,
without whitespace), which `assert` quotes in its failure message. -/
structure Site where
  line : Nat
  argTexts : List String
  deriving Repr, Inhabited

mutual

/-- Babble Core expressions. Everything is an expression; a block's value is its last
statement's. -/
inductive Expr where
  | lit (l : Lit)
  | var (name : String)
  /-- `def`/`var name: T = value`; `name` is already declared in the enclosing scope. -/
  | decl (mutable : Bool) (name : String) (ty : Option Ty) (value : Option Expr)
  /-- `name = value`, or `name op= value` when `op` is given. -/
  | assign (name : String) (op : Option BinOp) (value : Expr)
  | unary (op : UnOp) (e : Expr)
  | binary (op : BinOp) (a b : Expr)
  /-- Short-circuit `and` / `or`. -/
  | and (a b : Expr)
  | or (a b : Expr)
  /-- `a..b` (`inclusive`) or `a..<b`. -/
  | range (a b : Expr) (inclusive : Bool)
  /-- `x in r` / `x not in r`. -/
  | isIn (x r : Expr) (negated : Bool)
  | ite (c t : Expr) (e : Option Expr)
  | while (c body : Expr)
  | forIn (name : String) (iterable body : Expr)
  /-- `( s1; s2; ... )` with the names its statements declare (hoisted, `BlockScopes`). -/
  | block (decls : List String) (stmts : List Expr)
  | fn (f : FnDef)
  | call (callee : Expr) (args : List Arg) (site : Site)
  | recurse
  | ret (e : Expr)
  | brk (e : Option Expr)
  | cont
  | throw (e : Expr)
  | tryCatch (body : Expr) (catches : List Catch) (fin : Option Expr)
  deriving Repr, Inhabited

/-- A function literal `fn (params): ret -> body`; `name` is the `def` it initializes, if any. -/
structure FnDef where
  name : Option String
  params : List Param
  ret : Option Ty
  body : Expr
  deriving Repr, Inhabited

structure Param where
  name : String
  ty : Option Ty
  default : Option Expr
  deriving Repr, Inhabited

/-- A call argument, optionally named (`f(x: 1)`). -/
structure Arg where
  name : Option String
  value : Expr
  deriving Repr, Inhabited

/-- `catch name: T then (...)`. Without a type the clause catches every non-`Error`. -/
structure Catch where
  name : Option String
  ty : Option Ty
  handler : Expr
  deriving Repr, Inhabited

end

end BabbleFormal.Core
