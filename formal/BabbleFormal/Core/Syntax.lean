/-
  BabbleFormal.Core.Syntax
  Abstract syntax of Babble Core: the expression-oriented subset of `Babble.g4` that the Lean
  reference interpreter executes (`BIP046-P3`).

  Babble Core keeps the dynamic semantics of the full language on its scalar and functional
  fragment: `int`/`long`/`double`/`bool`/`string`/`null` values, `def`/`var` block scoping with
  hoisted declarations, assignment and compound assignment, every scalar operator, `if`/`while`/
  `for` over ranges, `break`/`continue`/`return`, first-class closures with `recurse`, positional,
  named and default arguments, `throw`/`try`/`catch`/`finally`, and the object model of `BIP002`
and `BIP056` (classes, records, singleton objects, interfaces, enums). Type annotations are kept only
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
  /-- A function type with its parameters' types and its result's, if annotated; a generic
  one is `other "fn"`. Babble Core does not use it, Featherweight's translation does. -/
  | fn (params : List Ty) (ret : Option Ty)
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

/-- The kinds of class expressions: `class`, `record` (a value class), `object` (a singleton) and
`interface` (`BIP002`), and `enum` (`BIP056`). -/
inductive ClassKind where
  | cls | record | object | iface | enum
  deriving Repr, Inhabited, BEq, DecidableEq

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
  | nullCoalesce (a b : Expr)
  /-- `x in r` / `x not in r`. -/
  | isIn (x r : Expr) (negated : Bool)
  | ite (c t : Expr) (e : Option Expr)
  | while (c body : Expr)
  | forIn (name : String) (iterable body : Expr)
  /-- `( s1; s2; ... )` with the names its statements declare (hoisted, `BlockScopes`). -/
  | block (decls : List String) (stmts : List Expr)
  | fn (f : FnDef)
  | call (callee : Expr) (args : List Arg) (site : Site)
  /-- A self call in tail position (`BIP024-D1`, `D3`): it reuses the caller's stack frame. -/
  | selfCall (args : List Arg) (site : Site)
  | recurse
  | ret (e : Expr)
  | brk (e : Option Expr)
  | cont
  | throw (e : Expr)
  | tryCatch (body : Expr) (catches : List Catch) (fin : Option Expr)
  /-- A class, record, object or interface expression. -/
  | classE (c : ClassDef)
  /-- `obj.name`, or `obj?.name` (`safe`). -/
  | member (obj : Expr) (name : String) (safe : Bool)
  /-- `obj.name = value`, or `obj.name op= value`. -/
  | setMember (obj : Expr) (name : String) (op : Option BinOp) (value : Expr)
  /-- `super.name(args)` or `super(qual).name(args)`. -/
  | superCall (qual : Option String) (name : String) (args : List Arg) (site : Site)
  deriving Repr, Inhabited

/-- A class expression. Its body holds only member definitions and an optional parameterless
`init` block (the front end rejects other statements); `this` is the instance in the body and
the class itself in the `static` block. -/
structure ClassDef where
  kind : ClassKind
  /-- The `def` it initializes (the class's name), or empty. -/
  name : String
  params : List ClassParam
  /-- The interfaces it implements (an interface: extends). -/
  parents : List String
  members : List Member
  init : Option Expr
  statics : List Member
  /-- An `enum of T`, whose constants carry a `value`. -/
  valued : Bool := false
  deriving Repr, Inhabited

/-- A class parameter: plain (a constructor-local name) or, with `def`/`var` or in a `record`,
a member. -/
structure ClassParam where
  name : String
  /-- `some mutable` for a `def`/`var` parameter; `none` for a plain one. -/
  member : Option Bool
  priv : Bool
  ty : Option Ty
  default : Option Expr
  deriving Repr, Inhabited

/-- A member (or static) `private? def|var name: T = value`; an interface's abstract
requirement and an uninitialized field have no value. -/
structure Member where
  name : String
  mutable : Bool
  priv : Bool
  ty : Option Ty
  value : Option Expr
  deriving Repr, Inhabited

/-- A function literal `fn (params): ret -> body`; `name` is the `def` it initializes, if any. -/
structure FnDef where
  name : Option String
  params : List Param
  ret : Option Ty
  body : Expr
  /-- Whether the function has type parameters (`fn of T`), whose names may shadow types. -/
  generic : Bool := false
  /-- Whether the function declares an explicit bare `: void` return type (`BIP077-D5`). -/
  voidRet : Bool := false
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

/-- What a class's instances hold, slot by slot (`ClassShape`): the member parameters, then the
body's members, in order. A method is a member a function literal initializes. -/
structure MemberInfo where
  name : String
  mutable : Bool
  priv : Bool
  ty : Option Ty
  isMethod : Bool
  deriving Repr, Inhabited

def Member.isMethod (m : Member) : Bool :=
  -- A `var` initialized by a function literal is a mutable field (`BIP002`).
  match m.value with
  | some (.fn _) => !m.mutable
  | _ => false

def ClassDef.layout (c : ClassDef) : List MemberInfo :=
  let field (n : String) : MemberInfo :=
    { name := n, mutable := false, priv := false, ty := none, isMethod := false }
  -- An enum constant holds its built-in fields, then the enum's methods (`BIP056-D5`).
  if c.kind == .enum then
    [field "name", field "ordinal"] ++ (if c.valued then [field "value"] else [])
      ++ (c.members.filter (·.isMethod)).map fun m =>
        { name := m.name, mutable := false, priv := m.priv, ty := none, isMethod := true }
  else
  let params := c.params.filterMap fun p =>
    if c.kind == .record then
      some { name := p.name, mutable := false, priv := p.priv, ty := p.ty, isMethod := false }
    else p.member.map fun m =>
      { name := p.name, mutable := m, priv := p.priv, ty := p.ty, isMethod := false }
  params ++ c.members.map fun m =>
    { name := m.name, mutable := m.mutable, priv := m.priv, ty := m.ty, isMethod := m.isMethod }

/-- Whether `callee` names the function itself: `recurse`, the `def` it initializes, or, for a
method (`method`), `this.name`. -/
def Expr.isSelf (self : Option String) (method : Bool) : Expr → Bool
  | .recurse => true
  | .var n => !method && self == some n
  | .member (.var "this") n false => method && self == some n
  | _ => false

/-- Mark the self calls in tail position (`BIP024-D3`): the last statement of a block, both
branches of an `if`, the handlers of a `try` without `finally`, and the operand of a `return`
that no `try` protects. Nested function literals are left alone (they have their own `recurse`).
`prot` is set under a `try` body or anywhere in a `try` with `finally`. -/
def markTail : Nat → Option String → Bool → Bool → Bool → Expr → Expr
  | 0, _, _, _, _, e => e
  | f + 1, self, method, tail, prot, e =>
    let go := markTail f self method
    let sub := go false prot
    match e with
    | .call callee args site =>
      if tail && callee.isSelf self method then .selfCall args site
      else .call (sub callee) (args.map fun a => { a with value := sub a.value }) site
    | .ret v => .ret (go (!prot) prot v)
    | .block ds ss =>
      let n := ss.length
      .block ds (ss.zipIdx.map fun (s, i) => go (tail && i + 1 == n) prot s)
    | .ite c t el => .ite (sub c) (go tail prot t) (el.map (go tail prot))
    | .tryCatch b cs fin =>
      let hasFin := fin.isSome
      .tryCatch (go false true b)
        (cs.map fun c => { c with handler := go (tail && !hasFin) (prot || hasFin) c.handler })
        (fin.map (go false true))
    | .decl m n ty v => .decl m n ty (v.map sub)
    | .assign n op v => .assign n op (sub v)
    | .unary op a => .unary op (sub a)
    | .binary op a b => .binary op (sub a) (sub b)
    | .and a b => .and (sub a) (sub b)
    | .or a b => .or (sub a) (sub b)
    | .range a b i => .range (sub a) (sub b) i
    | .nullCoalesce a b => .nullCoalesce (sub a) (sub b)
    | .isIn x r neg => .isIn (sub x) (sub r) neg
    | .while c b => .while (sub c) (sub b)
    | .forIn n it b => .forIn n (sub it) (sub b)
    | .brk v => .brk (v.map sub)
    | .throw v => .throw (sub v)
    | e => e

/-- Mark the tail self calls of a function literal; a parameter named like the function hides
it. The literal of a class's method `m` calls itself as `this.m` (`BIP024`). -/
def FnDef.markTailCalls (d : FnDef) (method : Option String := none) : FnDef :=
  match method with
  | some m => { d with body := markTail 100000 (some m) true true false d.body }
  | none =>
    let self := match d.name with
      | some n => if d.params.any (·.name == n) then none else some n
      | none => none
    { d with body := markTail 100000 self false true false d.body }

end BabbleFormal.Core
