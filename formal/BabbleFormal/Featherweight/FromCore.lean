/-
  BabbleFormal.Featherweight.FromCore
  From Babble Core to Featherweight Babble (`BIP046-P3`): a translation of the fragment the two
  share, and a differential run of both on the `.batest.md` specifications.

  The translation follows Babble Core's own model of variables: every variable is a cell, so a
  block allocates a cell for each name it declares (hoisting), a `def` or `var` writes it, and a
  closure shares the cells it captures. Multi-parameter functions are curried, and every function
  binds `recurse` to a cell holding itself. Loops become recursion through a cell (Landin's knot),
  and `and`/`or`/`not` become `if`. Scalar operators are Featherweight's, which are Babble Core's;
  `-x` is `x * -1` and `~x` is `x ^ -1`, in `x`'s kind. A value annotated `long` or `double` (at a
  declaration, an assignment, a parameter, a return or a member) is widened by multiplying it by
  one of that kind, as `Value.widen` does. `null` is the exception value `-1`, which the
  fragment never throws. `return`, `break` and `continue` outside tail position record the jump
  in a cell and throw `null`, which the enclosing function or loop catches; user `catch` clauses
  and `finally` let it through.

  The translation is typed for programs without objects, so that `Check.lean`'s verified checker
  accepts it and type safety covers it: parameters carry the types their declarations give,
  every function is viewed `const borrowed` and one of no parameter takes `null`, cells start
  with a default of their kind, arguments are widened at calls, statements whose value is
  discarded need no `null` of the type of their other values, and output is a string cell when
  every printed value is a scalar.

  Classes, records, singleton objects, interfaces and enums are objects of the heap (see
  *Objects* below): each instance carries the dispatchers that read and write its members, with
  Babble Core's run-time checks, so a member access needs no static knowledge of its receiver's
  class. A class is an object too, holding its static members (an enum's constants among them)
  and its constructor; an interface's object holds makers of its default methods, which bind
  `this` to the receiver they are read from, as an enum's methods do. Operator methods, record
  equality and enum ordering apply to operands known to be instances: constructed in place,
  `this`, an enum's constant, or annotated with a class's name.

  Output is a chain of objects in the heap: the cell at location 0 holds the latest piece
  printed, which links to the previous one. A piece is a value, rendered as `String.valueOf`
  renders it; a printed concatenation with a string literal prints its operands one after the
  other, so that the decoder renders the instances among them. `exception("m")` and a failing
  `assert` throw an exception value whose code indexes the message Babble Core reports; code 0
  is Featherweight's `// by zero`, Java's `ArithmeticException`; a message with an operand
  (`Duplicate enum value: 7`) is an object holding the code and the operand. A record prints its
  fields as Babble Core's `showV` does, a class its name, and an enum's constant its name.

  The translation is not proven: it is checked by running both interpreters on every
  `.batest.md` case that Babble Core passes and that the translation accepts, and comparing their
  standard output and uncaught exceptions. A class definition without static members, and a
  function literal outside the fragment, have no effect when evaluated: they become an opaque
  value, on which any operation is stuck, so a program that uses them is not judged. What the
  translation rejects is outside the shared fragment: safe navigation, comparisons with `null`,
  typed `catch` clauses, named and default arguments. A concatenation of a string and an instance
  outside `print` is stuck, as Featherweight's `+` takes scalars only.
-/
import BabbleFormal.Core.Run
import BabbleFormal.Featherweight.Exec
import BabbleFormal.Featherweight.Check

namespace BabbleFormal.Featherweight.FromCore

abbrev CE := BabbleFormal.Core.Expr
abbrev FE := BabbleFormal.Featherweight.Expr

/-- What the translation knows statically of a value. -/
inductive Kind where
  | int | bool | long | double | string | null | unknown
  /-- A number or a string, whatever its kind: its truth value is that it is not zero. -/
  | num
  /-- An exception value. -/
  | exn
  /-- A function of parameters of kinds `ps` (none for a function without parameters), curried,
  returning `r`. -/
  | fn (ps : List Kind) (r : Kind)
  /-- The class the translation defined `k`-th. -/
  | cls (k : Nat)
  /-- An instance of a class, or `null`. -/
  | obj
  deriving BEq, Inhabited

abbrev Scope := List (String × Kind)

/-- The Featherweight type of a value of kind `k`, if the kind is precise enough. Functions are
`const borrowed`: every closure can be viewed at that capability. -/
def Kind.toTy? : Kind → Option Ty
  | .int => some .int
  | .bool => some .bool
  | .long => some (.prim .long)
  | .double => some (.prim .double)
  | .string => some (.prim .string)
  | .exn | .null => some .exn
  | .fn ps r => do
    let r' ← r.toTy?
    if ps.isEmpty then pure (.fn .constBorrowed .exn r') else
    ps.attach.foldr (fun ⟨p, _⟩ acc => do pure (.fn .constBorrowed (← p.toTy?) (← acc)))
      (pure r')
  | _ => none

/-- The annotation of a parameter of kind `k`: its type, or `int` when it is unknown (the term
is then not well typed, which only the checker sees). -/
def Kind.annot (k : Kind) : Ty := k.toTy?.getD .int

/-- A value of kind `k` that a cell may hold until it is written: Babble Core never reads a
variable before its definition writes it. A function's is a function returning its result's
default, each of its curried layers viewed `const borrowed`. -/
def Kind.default : Kind → FE
  | .int => .int 0
  | .bool => .bool false
  | .long => .lit (.long 0)
  | .double => .lit (.double 0.0)
  | .string => .lit (.str "")
  | .fn ps r =>
    match ps with
    | [] => .view (.lam "%u" .exn r.default)
    | _ => ps.foldr (fun p acc => .view (.lam "%d" p.annot acc)) r.default
  | _ => .exn (-1)

def Kind.sk? : Kind → Option SK
  | .int => some .int
  | .bool => some .bool
  | .long => some .long
  | .double => some .double
  | .string => some .string
  | _ => none

def Kind.ofSK : SK → Kind
  | .int => .int
  | .bool => .bool
  | .long => .long
  | .double => .double
  | .string => .string

/-- A number or a string. -/
def Kind.isNum : Kind → Bool
  | .int | .long | .double | .string | .num => true
  | _ => false

/-- What the output decoder needs of a class: instances of the `k`-th class are objects of
Featherweight class `2k + 1`, and the class itself an object of class `2k + 2`. -/
structure ClassMeta where
  name : String
  kind : Core.ClassKind
  layout : List Core.MemberInfo
  /-- The default methods its instances inherit from its interfaces. -/
  inherited : List String := []
  /-- An interface's default methods, its own and inherited ones (`collectDefaults`): the class
  object holds a maker of each from field `defBase` on. -/
  defaults : List String := []
  defBase : Nat := 0
  /-- The variables bound to its interfaces while it is defined, with their classes. -/
  parents : List (String × Nat) := []
  /-- An enum's constants, aliases included. -/
  constants : List String := []
  statics : List String := []

structure TState where
  fresh : Nat := 0
  /-- The message Babble Core reports for each exception code. -/
  messages : Array String := #["java.lang.ArithmeticException: / by zero"]
  /-- Why each opaque value is outside the fragment. -/
  opaques : Array String := #[]
  /-- Member names: a member access passes its name's index to the receiver's dispatcher. -/
  names : Array String := #[]
  classes : Array ClassMeta := #[]
  /-- Whether the output is a string cell, which needs every printed value to be a scalar;
  otherwise it is a chain of objects. -/
  strOut : Bool := true

abbrev TM := StateT TState (Except String)

def fresh (base : String) : TM String := do
  let s ← get
  set { s with fresh := s.fresh + 1 }
  pure s!"%{base}{s.fresh}"

def msgCode (m : String) : TM Int := do
  let s ← get
  match s.messages.findIdx? (· == m) with
  | some i => pure i
  | none =>
    set { s with messages := s.messages.push m }
    pure s.messages.size

/-- The exception value of a Babble exception with message `m`. -/
def raise (m : String) : TM FE := do pure (.throw (.exn (← msgCode m)))

def nameKey (name : String) : TM Int := do
  let s ← get
  match s.names.findIdx? (· == name) with
  | some i => pure i
  | none =>
    set { s with names := s.names.push name }
    pure s.names.size

/-- `null`. -/
def nullE : FE := .exn (-1)

/-- A value outside the fragment whose creation has no effect (a class without a static block,
a function the translation rejects), with the reason: every use of it is stuck, and it cannot be
printed. -/
def opaqueV (why : String) : TM FE := do
  let s ← get
  set { s with opaques := s.opaques.push why }
  pure (.exn (-2 - s.opaques.size))

/-- Why a translation with string output restarts with an object chain. -/
def chainMsg : String := "%chain"

/-- Translate with `act`, or, if it fails, roll back and run `alt` with the reason. A restart
with an object chain is not a failure that `alt` handles. -/
def orElse (act : TM α) (alt : String → TM α) : TM α := do
  let st ← get
  match act.run st with
  | .ok (r, st') => set st'; pure r
  | .error why => if why == chainMsg then throw why else alt why

/-- The cells that signal a `return` (`%rf`, `%rv`) or a `break`/`continue` (`%bk`) in flight.
They are bound only in functions and loops that need them, and an exception carries the jump. -/
def pending (sc : Scope) : Option FE :=
  let ret : Option FE := if (sc.lookup "%ret").isSome then some (.deref (.var "%rf")) else none
  let brk : Option FE := if (sc.lookup "%bk").isSome then
    some (.ite (.bin .eq (.deref (.var "%bk")) (.int 0)) (.bool false) (.bool true)) else none
  match ret, brk with
  | some r, some b => some (.ite r (.bool true) b)
  | some r, none => some r
  | none, b => b

def outVar : String := "%out"

/-- Print a value: append it to the string cell, or to the chain of objects. -/
def emit (str : Bool) (payload : FE) : FE :=
  if str then .assign (.var outVar) (.bin .add (.deref (.var outVar)) payload)
  else .assign (.var outVar) (.new .mutShared 0 (.cons payload (.cons (.deref (.var outVar)) .nil)))

/-- Whether `e` throws once its bindings are evaluated. -/
def throws : FE → Bool
  | .throw _ => true
  | .letE _ _ b => throws b
  | _ => false

/-- `a; b`, or `a` alone when it always throws: `b` never runs then, and the checker needs no
type for a `throw` in a binding. -/
def seqE (a b : FE) : FE := if throws a then a else .letE "%_" a b

def notE (a : FE) : FE := .ite a (.bool false) (.bool true)

def lamE (x : String) (b : FE) : FE := .lam x .int b

/-- A function of no parameter takes `null`, an exception value. -/
def lamU (b : FE) : FE := .lam "%u" .exn b

/-- The truth value of a translated term, as `Truth.test` gives it. -/
def truth (k : Kind) (e : FE) : TM FE :=
  match k with
  | .int | .long | .double | .string | .num => pure (notE (.bin .eq e (.int 0)))
  | .bool | .unknown | .cls _ | .obj => pure e
  | .null | .exn => throw "a condition on null"
  | .fn .. => throw "a condition on a function"

def merge (a b : Kind) : Kind :=
  if a == b then a else if a.isNum && b.isNum then .num else .unknown

/-- `Value.widen`: a value annotated `long` or `double` is widened to it, by multiplying it by
one of that kind (exact, and `-0.0` stays negative). -/
def widen (ty : Option Core.Ty) (x : FE × Kind) : FE × Kind :=
  match ty, x.2 with
  | _, .null => x
  | some .long, .long => x
  | some .long, _ => (.bin .mul x.1 (.lit (.long 1)), .long)
  | some .double, .double => x
  | some .double, _ => (.bin .mul x.1 (.lit (.double 1.0)), .double)
  | _, _ => x

/-- The scope key of the type a variable was declared with, which assignments widen to. -/
def tyKey (name : String) : String := "%ty:" ++ name

def tyKind : Option Core.Ty → Kind
  | some .long => .long
  | some .double => .double
  | _ => .unknown

def kindTy : Kind → Option Core.Ty
  | .long => some .long
  | .double => some .double
  | _ => none

/-- The declared types of the declarations among a block's statements. -/
def declTypes (stmts : List CE) : List (String × Kind) :=
  stmts.filterMap fun
    | .decl _ name ty _ => some (tyKey name, tyKind ty)
    | _ => none

mutual

/-- What a type annotation tells of a value: a class name in scope types its instances. -/
def kindOfT (sc : Scope) : Core.Ty → Kind
  | .int => .int
  | .bool => .bool
  | .long => .long
  | .double => .double
  | .string => .string
  | .exception => .exn
  | .fn ps r => .fn (kindsOfTs sc ps) (kindOfTy sc r)
  | .other name =>
    match sc.lookup name with
    | some (.cls _) => .obj
    | _ => .unknown

def kindsOfTs (sc : Scope) : List Core.Ty → List Kind
  | [] => []
  | t :: ts => kindOfT sc t :: kindsOfTs sc ts

def kindOfTy (sc : Scope) : Option Core.Ty → Kind
  | some t => kindOfT sc t
  | none => .unknown

end

/-- Widen an argument to the kind of its parameter, as `widen` does to the declared type. -/
def widenTo (k : Option Kind) (x : FE × Kind) : FE × Kind :=
  match k with
  | some .long => widen (some .long) x
  | some .double => widen (some .double) x
  | _ => x

/-- Whether a term is a string: a literal, or a concatenation with one. -/
def isStr : Nat → CE → Bool
  | 0, _ => false
  | _ + 1, .lit (.str _) => true
  | n + 1, .binary .add a _ => isStr n a
  | _, _ => false

/-- The scope after statement `s` of kind `k`: a declaration records its kind, the declared
type's or its value's. -/
def declared (sc : Scope) (s : CE) (k : Kind) : Scope :=
  match s with
  | .decl m name ty _ =>
    let k' := match kindOfTy sc ty with
      | .unknown => if m && k == .null then .unknown else k
      | k' => k'
    (name, k') :: sc
  | _ => sc

/-- The cells of a loop: its result `%lr`, and `%bk` if a `break` or `continue` needs it. -/
def loopCells (mech : Bool) (body : FE) : FE :=
  .letE "%lr" (.ref nullE) (if mech then .letE "%bk" (.ref (.int 0)) body else body)

/-- The initial value of the cell a loop ties its knot through. -/
def loopDefault : FE := (Kind.fn [] .null).default

/-- One iteration: run the body into `%lr`, then `next`. With `%bk`, a `break` stops the loop
and a `continue` goes on to `next`. -/
def iterate (mech keep : Bool) (body next : FE) : TM FE := do
  let body := if keep then .assign (.var "%lr") body else body
  if !mech then return seqE body next
  let s ← fresh "s"
  let x ← fresh "x"
  let c ← fresh "c"
  let handler : FE := .letE c (.deref (.var "%bk")) (seqE (.assign (.var "%bk") (.int 0))
    (.ite (.bin .eq (.var c) (.int 0)) (.throw (.var x)) (.var c)))
  pure (.letE s (.tryE (seqE body (.int 0)) x handler)
    (.ite (.bin .eq (.var s) (.int 1)) (.deref (.var "%lr")) next))

/-- Wrap `body` in the cells of the declarations `ds`, each holding the default of the kind its
declaration gives it in `sc` until the declaration runs. -/
def hoist (sc : Scope) (ds : List String) (body : FE) : FE :=
  ds.foldr (fun d acc => .letE d (.ref ((sc.lookup d).getD .unknown).default) acc) body

/-! ### Objects

An instance, or a class with its static members, is an object whose fields are its getter and
setter dispatchers, whether its constructor is still running, its constructor (for a class),
and then, for each member slot, its value and whether its definition has run. A member access
calls the receiver's dispatcher with the member name's index, so it needs no static knowledge
of the receiver's class, and the dispatcher makes Babble Core's checks: private members, members
used before their definition, read-only record and `def` members, and methods. -/

def fGet : Nat := 0
def fSet : Nat := 1
def fInit : Nat := 2
def fCtor : Nat := 3
def fId : Nat := 4
def fEq : Nat := 5
def fCls : Nat := 6
def slotVal (i : Nat) : Nat := 7 + 2 * i
def slotDef (i : Nat) : Nat := 8 + 2 * i

/-- The fields of a new object: its dispatchers, whether its constructor runs, its class's
constructor, its identity, its equality, its class's identity, its slots (a value and whether
it is defined), and, for an interface, the makers of its default methods. -/
def newFields (getD setD eqD : FE) (init : Bool) (ctor id cls : FE) (slots : List (FE × Bool))
    (extra : List FE := []) : Exprs :=
  let rest := (slots.map fun (v, d) => [v, .bool d]).flatten
  ([getD, setD, .bool init, ctor, id, eqD, cls] ++ rest ++ extra).foldr .cons .nil

/-- `n` undefined slots. -/
def undefSlots (n : Nat) : List (FE × Bool) := List.replicate n (nullE, false)

/-- The counter of object identities. -/
def oidVar : String := "%oid"

/-- Bind `x` to a fresh object identity in `body`. -/
def withId (x : String) (body : FE) : FE :=
  .letE x (.deref (.var oidVar))
    (seqE (.assign (.var oidVar) (.bin .add (.var x) (.int 1))) body)

def apps (f : FE) (args : List FE) : FE := args.foldl .app f

/-- A term that is stuck, with the reason: Featherweight cannot judge a run that reaches it. -/
def stuckE (why : String) : TM FE := do pure (.app (← opaqueV why) nullE)

/-- `Operators.structuralEqual` of two scalars, as terms without effects: numbers compare as
`Double.compare(x, y) == 0` does (`NaN` equals itself and `-0.0` differs from `0.0`), other
scalars by equality. -/
def totalEq (x y : FE) : FE :=
  let nan (z : FE) : FE := .bin .ne z z
  let one : FE := .lit (.double 1.0)
  .ite (nan x) (nan y)
    (.ite (.bin .eq x y)
      (.ite (.bin .eq x (.int 0)) (.bin .eq (.bin .div one x) (.bin .div one y)) (.bool true))
      (.bool false))

/-- `fn (a, b)`: `Operators.equal` of instance `a` and value `b`. A record equals an instance of
the same class whose slots are structurally equal (`kinds` gives the kind of each slot, `none`
for a method); other instances are equal only to themselves. -/
def eqDispatch (record : Bool) (kinds : List (Option Kind)) : TM FE := do
  let a : FE := .var "%ea"
  let b : FE := .var "%eb"
  if !record then
    return lamE "%ea" (lamE "%eb" (.bin .eq (.get a fId) (.get b fId)))
  let mut same : FE := .bool true
  for (k, i) in kinds.zipIdx.reverse do
    let some k := k | continue
    let u : FE := .get a (slotVal i)
    let v : FE := .get b (slotVal i)
    let cmp ← match k with
      | .int | .long | .double | .string | .bool | .num => pure (totalEq u v)
      | .obj => pure (apps (.get u fEq) [u, v])
      | _ => stuckE "record equality on a field of unknown type"
    let da : FE := .get a (slotDef i)
    let db : FE := .get b (slotDef i)
    same := .ite (.ite da (.ite db cmp (.bool false)) (notE db)) same (.bool false)
  pure (lamE "%ea" (lamE "%eb" (.ite (.bin .eq (.get a fCls) (.get b fCls)) same (.bool false))))

/-- A member slot: `MemberInfo`, a static member, or an enum constant (`constant`, which only the
class's getter knows). An enum's methods are makers (`bound`): the getter applies them to the
receiver, which binds `this` as Babble Core's bound methods do. -/
structure Slot where
  name : String
  priv : Bool
  mutable : Bool
  isMethod : Bool
  bound : Bool := false
  constant : Bool := false
  /-- The type a written value is widened to. -/
  ty : Option Core.Ty := none

/-- Dispatch on the member name's key: `entries` in order, then `miss`. -/
def dispatch (entries : List (String × FE)) : TM FE := do
  let mut body : FE := .throw (.var "%miss")
  for (name, entry) in entries.reverse do
    body := .ite (.bin .eq (.var "%key") (.int (← nameKey name))) entry body
  pure body

/-- `fn (key, own, miss, self)`: the value of member `key` of `self`, read from outside
(`own` false) or through `this`; `miss` is the exception of a missing member. `pre` and `post`
are the built-in members before and after the slots (an enum's natives, inherited defaults). -/
def getDispatch (slots : List Slot) (pre post : List (String × FE) := []) : TM FE := do
  let self : FE := .var "%self"
  let mut entries : Array (String × FE) := #[]
  for (sl, i) in slots.zipIdx do
    let undef ← raise s!"Member used before definition: {sl.name}"
    let v : FE := .get self (slotVal i)
    let read : FE := .ite (.get self (slotDef i)) (if sl.bound then .app v self else v) undef
    let entry ← if sl.priv then do pure (.ite (.var "%own") read (← raise s!"{sl.name} is private"))
      else pure read
    entries := entries.push (sl.name, entry)
  pure (lamE "%key" (lamE "%own" (lamE "%miss" (lamE "%self"
    (← dispatch (pre ++ entries.toList ++ post))))))

/-- `fn (key, own, miss, self, v)`: write `v` to member `key` of `self`. An instance's own
members are writable while its constructor runs; `methods` are inherited default methods. -/
def setDispatch (slots : List Slot) (record : Bool) (methods : List String := []) : TM FE := do
  let self : FE := .var "%self"
  let mut entries : Array (String × FE) := #[]
  for (sl, i) in slots.zipIdx do
    if sl.constant then continue
    let write : FE := seqE (.set self (slotDef i) (.bool true))
      (.set self (slotVal i) (widen sl.ty (.var "%v", .unknown)).1)
    let checked ← if record then raise s!"Value members are read-only: {sl.name}"
      else if !sl.mutable then raise s!"Cannot assign to def member: {sl.name}"
      else do pure (.ite (.get self (slotDef i)) write
        (← raise s!"Member used before definition: {sl.name}"))
    let main : FE := .ite (.ite (.var "%own") (.get self fInit) (.bool false)) write checked
    let entry ← if sl.isMethod then raise s!"Cannot assign method: {sl.name}" else pure main
    let entry ← if sl.priv then do
        pure (.ite (.var "%own") entry (← raise s!"{sl.name} is private"))
      else pure entry
    entries := entries.push (sl.name, entry)
  for m in methods do
    entries := entries.push (m, ← raise s!"Cannot assign method: {m}")
  pure (lamE "%key" (lamE "%own" (lamE "%miss" (lamE "%self" (lamE "%v"
    (← dispatch entries.toList))))))

/-- Read member `name` of the object `recv` evaluates to. -/
def getMember (recv : FE) (name : String) (own : Bool) : TM FE := do
  let r ← fresh "r"
  let key ← nameKey name
  let miss ← msgCode s!"No such member: {name}"
  pure (.letE r recv
    (apps (.get (.var r) fGet) [.int key, .bool own, .exn miss, .var r]))

/-- Write `v` to member `name` of the object the variable `r` holds. -/
def setMember (r : String) (name : String) (own : Bool) (v : FE) : TM FE := do
  let key ← nameKey name
  let miss ← msgCode s!"No such member: {name}"
  pure (apps (.get (.var r) fSet) [.int key, .bool own, .exn miss, .var r, v])

/-- `a op b` on translated operands, evaluated left to right: Featherweight's operators are Babble
Core's on scalars, and instances call their operator methods. -/
def binop (op : Core.BinOp) (a : FE × Kind) (b : FE × Kind) : TM (FE × Kind) := do
  if a.2 == .obj then
    -- An arithmetic or bitwise operator on an instance calls its operator method.
    if let some m := op.method? then
      let x ← fresh "a"
      let y ← fresh "b"
      return (.letE x a.1 (.letE y b.1 (.app (← getMember (.var x) m false) (.var y))), .unknown)
  let isObj := a.2 == .obj || b.2 == .obj
  match op with
  | .eq | .ne =>
    if isObj then
      let neg (e : FE) : FE := if op == .ne then notE e else e
      match a.2, b.2 with
      | .null, _ | _, .null => throw "comparison with null"
      | ka, kb =>
        if ka.isNum || kb.isNum || ka == .bool || kb == .bool then
          -- An instance never equals a scalar.
          return (seqE a.1 (seqE b.1 (neg (.bool false))), .bool)
        let x ← fresh "a"
        let y ← fresh "b"
        return (.letE x a.1 (.letE y b.1 (neg (apps (.get (.var x) fEq) [.var x, .var y]))),
          .bool)
  | .lt | .le | .gt | .ge =>
    if a.2 == .obj then
      -- `compareTo`: enum constants compare by ordinal, Babble Core's slot 1 (`BIP056-D6`).
      let d ← fresh "d"
      let x ← fresh "a"
      let y ← fresh "b"
      let dv : FE := .var d
      let cmp : FE := match op with
        | .lt => .bin .lt dv (.int 0)
        | .gt => .bin .lt (.int 0) dv
        | .le => notE (.bin .lt (.int 0) dv)
        | _ => notE (.bin .lt dv (.int 0))
      return (.letE x a.1 (.letE y b.1
        (.letE d (.bin .sub (.get (.var x) (slotVal 1)) (.get (.var y) (slotVal 1))) cmp)), .bool)
    if isObj then throw "comparison of instances"
  | _ => pure ()
  if (op == .eq || op == .ne) && (a.2 == .null || b.2 == .null) then
    throw "comparison with null"
  if op == .add && a.2 == .string && b.2 == .null then
    -- `String.valueOf(null)`.
    let x ← fresh "a"
    return (.letE x a.1 (seqE b.1 (.bin .add (.var x) (.lit (.str "null")))), .string)
  -- The kind of the result: `sigK`'s when the operands' kinds are known.
  let k : Kind := match a.2.sk?, b.2.sk? with
    | some x, some y => (BinOp.sigK op x y).elim .unknown Kind.ofSK
    | _, _ => match op with
      | .eq | .ne | .lt | .le | .gt | .ge => .bool
      | .bitAnd | .bitOr | .bitXor => .unknown
      | _ => .num
  pure (.bin op a.1 b.1, k)

mutual

/-- Translate a Babble Core term in `scope`. `tail` marks the tail position of a function body,
where `return e` is `e`. -/
def tr : Nat → Scope → Bool → CE → TM (FE × Kind)
  | 0, _, _, _ => throw "too deep"
  | n + 1, sc, tail, e =>
    match e with
    | .lit l =>
      match l with
      | .null => pure (nullE, .null)
      | .bool b => pure (.bool b, .bool)
      | .int i => if Core.InRange .i32 i then pure (.int i, .int) else throw "int out of range"
      | .long i =>
        if Core.InRange .i64 i then pure (.lit (.long i), .long) else throw "long out of range"
      | .double f => pure (.lit (.double f), .double)
      | .str s => pure (.lit (.str s), .string)
    | .var x =>
      match sc.lookup x with
      | some k => pure (.deref (.var x), k)
      | none => throw s!"the name {x} as a value"
    | .recurse =>
      if (sc.lookup "recurse").isSome then pure (.deref (.var "recurse"), .unknown)
      else throw "recurse outside a function"
    | .decl _ name ty value => do
      -- A class's own methods construct it by the name its definition initializes.
      let sc' ← match value with
        | some (.classE c) =>
          if c.name == name then do pure ((name, Kind.cls (← get).classes.size) :: sc) else pure sc
        | _ => pure sc
      let (v, k) ← match value with
        | some ve => do pure (widen ty (← tr n sc' false ve))
        | none => pure (nullE, .null)
      if name == "_" then pure (v, k)
      else if (sc.lookup name).isSome then pure (.assign (.var name) v, k)
      else throw s!"{name} is not declared"
    | .assign name op value => do
      let some k0 := sc.lookup name | throw s!"no variable {name}"
      let ty := kindTy ((sc.lookup (tyKey name)).getD .unknown)
      let (v, k) ← tr n sc false value
      match op with
      | none =>
        let (v, k) := widen ty (v, k)
        pure (.assign (.var name) v, k)
      | some o =>
        let (r, k') := widen ty (← binop o (.deref (.var name), k0) (v, k))
        pure (.assign (.var name) r, k')
    | .unary op a => do
      let (a', k) ← tr n sc false a
      match op, k with
      | .neg, .obj => pure (.app (← getMember a' "neg" false) nullE, .unknown)
      | .bitNot, .obj => pure (.app (← getMember a' "bitNot" false) nullE, .unknown)
      | _, _ =>
      -- `-a` is `a * -1` and `~a` is `a ^ -1`, in `a`'s kind.
      let k' := if k.isNum then k else .num
      match op with
      | .neg => pure (.bin .mul a' (.int (-1)), k')
      | .bitNot => pure (.bin .bitXor a' (.int (-1)), k')
      | .not => pure (notE (← truth k a'), .bool)
    | .binary op a b => do
      let x ← tr n sc false a
      let y ← tr n sc false b
      binop op x y
    | .and a b => do
      let (a', ka) ← tr n sc false a
      let (b', kb) ← tr n sc false b
      pure (.ite (← truth ka a') (← truth kb b') (.bool false), .bool)
    | .or a b => do
      let (a', ka) ← tr n sc false a
      let (b', kb) ← tr n sc false b
      pure (.ite (← truth ka a') (.bool true) (← truth kb b'), .bool)
    | .isIn x (.range a b incl) negated => do
      let (x', _) ← tr n sc false x
      let (a', _) ← tr n sc false a
      let (b', _) ← tr n sc false b
      let tx ← fresh "x"
      let tlo ← fresh "lo"
      let thi ← fresh "hi"
      let above : FE := notE (.bin .lt (.var tx) (.var tlo))
      let below : FE :=
        if incl then notE (.bin .lt (.var thi) (.var tx)) else .bin .lt (.var tx) (.var thi)
      let inside : FE := .ite above below (.bool false)
      pure (.letE tx x' (.letE tlo a' (.letE thi b' (if negated then notE inside else inside))),
        .bool)
    | .ite c t el => do
      let (c', kc) ← tr n sc false c
      let (t', kt) ← tr n sc tail t
      let (e', ke) ← match el with
        | some ee => tr n sc tail ee
        | none => pure (nullE, .null)
      pure (.ite (← truth kc c') t' e', merge kt ke)
    | .while .. => trLoop n sc true e
    | .forIn _ (.range ..) _ => trLoop n sc true e
    | .block decls stmts => do
      let sc' := decls.map (·, Kind.unknown) ++ declTypes stmts ++ sc
      let (b, k, sc'') ← trStmts n sc' tail false stmts
      pure (hoist sc'' decls b, k)
    | .fn f => do
      -- Creating a closure has no effect: one outside the fragment is opaque until it is used.
      orElse (trFn n sc f) fun why => do pure (← opaqueV why, .unknown)
    | .call callee args site => trCall n sc callee args site
    | .selfCall args site =>
      if (sc.lookup "recurse").isSome then trCall n sc .recurse args site
      else throw "self call outside a function"
    | .ret v =>
      if tail then tr n sc false v
      else if (sc.lookup "%ret").isSome then do
        let (v', _) ← tr n sc false v
        pure (seqE (.assign (.var "%rv") v') (seqE (.assign (.var "%rf") (.bool true))
          (.throw nullE)), .unknown)
      else throw "return outside tail position"
    | .throw v => do
      let (v', _) ← tr n sc false v
      pure (.throw v', .unknown)
    | .tryCatch body clauses fin => do
      -- `tail` does not reach through `finally`, which runs after the body and the handler.
      let tail := tail && fin.isNone
      let (b', kb) ← tr n sc tail body
      let (caught, k) ← match clauses with
        | [] => pure (b', kb)
        | c :: _ => do
          -- Only a first clause that catches every exception: the others are unreachable.
          match c.ty with
          | none | some (.other "any") | some (.other "Exception")
          | some (.other "RuntimeException") => pure ()
          | _ => throw "typed catch"
          let x := c.name.getD "%e"
          let (h', kh) ← tr n ((x, .unknown) :: (tyKey x, .unknown) :: sc) tail c.handler
          let tx ← fresh "e"
          let h'' : FE := .letE x (.ref (.var tx)) h'
          -- A `return`, `break` or `continue` in flight passes through the handler.
          let h'' := match pending sc with
            | some p => .ite p (.throw (.var tx)) h''
            | none => h''
          pure (.tryE b' tx h'', merge kb kh)
      match fin with
      | none => pure (caught, k)
      | some fe => do
        -- An exception from `finally` replaces a value, but not a primary exception. Its value
        -- is discarded.
        let (f', _) ← trD n sc fe
        let v ← fresh "v"
        let x ← fresh "x"
        let y ← fresh "y"
        -- A jump in flight runs `finally` without suppressing its exceptions.
        let primary : FE := seqE (.tryE (seqE f' nullE) y nullE) (.throw (.var x))
        let onThrow := match pending sc with
          | some p => .ite p (seqE f' (.throw (.var x))) primary
          | none => primary
        pure (.letE v (.tryE caught x onThrow) (seqE f' (.var v)), k)
    | .range .. => throw "ranges as values"
    | .isIn .. => throw "in over a non-range"
    | .forIn .. => throw "for over a non-range"
    | .brk v =>
      if (sc.lookup "%bk").isSome then do
        let (v', _) ← match v with
          | some ve => tr n sc false ve
          | none => pure (nullE, .null)
        -- A loop whose value is discarded does not keep it.
        let keep := sc.lookup "%lrd" != some .bool
        pure (seqE (if keep then .assign (.var "%lr") v' else v')
          (seqE (.assign (.var "%bk") (.int 1)) (.throw nullE)), .unknown)
      else throw "break"
    | .cont =>
      if (sc.lookup "%bk").isSome then
        pure (seqE (.assign (.var "%bk") (.int 2)) (.throw nullE), .unknown)
      else throw "continue"
    | .classE c =>
      orElse (trClass n sc c) fun why => do
        -- Defining a class with no static member, no instance and no default member value
        -- other than a function has no effect: it is opaque until it is used.
        let inert := c.statics.isEmpty && c.kind != .enum && c.kind != .object &&
          (c.kind != .iface || c.members.all fun m => match m.value with
            | none | some (.fn _) => true
            | _ => false)
        if inert then pure (← opaqueV why, .unknown) else throw why
    | .member o name safe => do
      if safe then throw "safe navigation"
      let (o', ko) ← tr n sc false o
      -- An enum's constant is an instance.
      let k ← match ko with
        | .cls kc => do
          let some m := (← get).classes[kc]? | pure Kind.unknown
          pure (if m.constants.contains name && !m.statics.contains name then .obj else .unknown)
        | _ => pure .unknown
      pure (← getMember o' name o.isThis, k)
    | .setMember o name op value => do
      -- The receiver is evaluated first, and for `op=` the member is read before the value.
      let (o', _) ← tr n sc false o
      let r ← fresh "r"
      let own := o.isThis
      let (v', k) ← tr n sc false value
      match op with
      | none => pure (.letE r o' (← setMember r name own v'), k)
      | some bop =>
        let cur ← fresh "cur"
        let (nv, k') ← binop bop (.var cur, .unknown) (v', k)
        pure (.letE r o' (.letE cur (← getMember (.var r) name own) (← setMember r name own nv)),
          k')
    | .superCall qual name args _ => do
      -- `super.m(args)` calls the default `m` of the one interface of the enclosing class that
      -- provides it, `super(I).m(args)` that of `I`, bound to `this`.
      let some (.cls k) := sc.lookup "$class" | throw "super outside a class"
      if (sc.lookup "this").isNone then throw "super outside a class"
      if args.any (·.name.isSome) then throw "named arguments"
      let classes := (← get).classes
      let some m := classes[k]? | throw "super"
      let (target, fld) ← match qual with
        | some q =>
          match sc.lookup q with
          | some (.cls t) =>
            match classes[t]? with
            | some pm =>
              match pm.defaults.idxOf? name with
              | some j => pure ((.deref (.var q) : FE), pm.defBase + j)
              | none => throw "super without a default"
            | none => throw "super"
          | _ => throw "super of an unknown interface"
        | none =>
          let cands := m.parents.filterMap fun (pv, kp) =>
            classes[kp]?.bind fun pm =>
              (pm.defaults.idxOf? name).map fun j => ((.var pv : FE), pm.defBase + j)
          match cands with
          | [c] => pure c
          | _ => throw "ambiguous super"
      let mut call : FE := .app (.get target fld) (.deref (.var "this"))
      for a in args do
        let (a', _) ← tr n sc false a.value
        call := .app call a'
      if args.isEmpty then call := .app call nullE
      pure (call, .unknown)

/-- A loop body, and whether it needs the `break`/`continue` cell `%bk`. -/
def trLoopBody : Nat → Scope → Bool → CE → TM (Bool × FE)
  | 0, _, _, _ => throw "too deep"
  | n + 1, sc, keep, body =>
    let sc := ("%lrd", if keep then Kind.null else .bool) :: sc
    let trB (sc : Scope) : TM FE := do
      if keep then do let (b, _) ← tr n sc false body; pure b
      else do let (b, _) ← trD n sc body; pure b
    orElse (do pure (false, ← trB sc)) fun why => do
      if why != "break" && why != "continue" then throw why
      pure (true, ← trB (("%bk", .unknown) :: sc))

/-- A `while` loop, or a `for` over a range: a function tied through the cell `w` that runs one
iteration and calls itself. Its value, the last iteration's or a `break`'s, is kept in `%lr`
unless it is discarded (`keep` false). -/
def trLoop : Nat → Scope → Bool → CE → TM (FE × Kind)
  | 0, _, _, _ => throw "too deep"
  | n + 1, sc, keep, e =>
    match e with
    | .while c body => do
      let (c', kc) ← tr n sc false c
      let (mech, b') ← trLoopBody n sc keep body
      let w ← fresh "w"
      let again : FE := .app (.deref (.var w)) nullE
      let loop : FE := lamU (.ite (← truth kc c') (← iterate mech keep b' again)
        (.deref (.var "%lr")))
      pure (loopCells mech (.letE w (.ref loopDefault) (seqE (.assign (.var w) loop) again)),
        if keep then .unknown else .null)
    | .forIn name (.range a b incl) body => do
      let (a', ka) ← tr n sc false a
      let (b', kb) ← tr n sc false b
      let kv : Kind := if ka == .long || kb == .long then .long else .int
      let (mech, body') ← trLoopBody n ((name, kv) :: (tyKey name, .unknown) :: sc) keep body
      let lo ← fresh "lo"
      let hi ← fresh "hi"
      let i ← fresh "i"
      let w ← fresh "w"
      let again : FE := .app (.deref (.var w)) nullE
      let more : FE :=
        if incl then notE (.bin .lt (.var hi) (.deref (.var i)))
        else .bin .lt (.deref (.var i)) (.var hi)
      -- Babble Core's counter is unbounded: an inclusive range stops at its end before the
      -- counter would wrap.
      let incr : FE := seqE (.assign (.var i) (.bin .add (.deref (.var i)) (.int 1))) again
      let next : FE :=
        if incl then .ite (.bin .eq (.deref (.var i)) (.var hi)) (.deref (.var "%lr")) incr
        else incr
      let iter ← iterate mech keep (.letE name (.ref (.deref (.var i))) body') next
      let loop : FE := lamU (.ite more iter (.deref (.var "%lr")))
      pure (.letE lo a' (.letE hi b' (.letE i (.ref (.var lo))
        (loopCells mech (.letE w (.ref loopDefault) (seqE (.assign (.var w) loop) again))))),
        if keep then .unknown else .null)
    | _ => throw "not a loop"

/-- A statement whose value is discarded: an `if` without `else` and a loop then need no
`null` of the type of their other values. Its value may be of any type. -/
def trD : Nat → Scope → CE → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, e =>
    match e with
    | .ite c t el => do
      let (c', kc) ← tr n sc false c
      let (t', _) ← trD n sc t
      let e' ← match el with
        | some ee => do let (e', _) ← trD n sc ee; pure (seqE e' nullE)
        | none => pure nullE
      pure (.ite (← truth kc c') (seqE t' nullE) e', .null)
    | .block decls stmts => do
      let sc' := decls.map (·, Kind.unknown) ++ declTypes stmts ++ sc
      let (b, _, sc'') ← trStmts n sc' false true stmts
      pure (hoist sc'' decls b, .null)
    | .while .. => trLoop n sc false e
    | .forIn _ (.range ..) _ => trLoop n sc false e
    | _ => tr n sc false e

/-- A block's statements: their values in sequence, the last one's being the block's. A
declaration's kind is recorded for the statements after it. -/
def trStmts : Nat → Scope → Bool → Bool → List CE → TM (FE × Kind × Scope)
  | 0, _, _, _, _ => throw "too deep"
  | _ + 1, sc, _, _, [] => pure (nullE, .null, sc)
  | n + 1, sc, tail, discard, s :: rest => do
    let last := rest.isEmpty
    let (s', k) ← if last && !discard then tr n sc tail s else trD n sc s
    let sc' := declared sc s k
    if last then return (s', k, sc')
    let (r, kr, sc'') ← trStmts n sc' tail discard rest
    pure (seqE s' r, kr, sc'')

/-- The statements of a function body with early returns: each statement that returns early
runs under a handler, and the function returns `%rv` after it if `%rf` is set. -/
def trStmtsRet : Nat → Scope → List CE → TM (FE × Kind × Scope)
  | 0, _, _ => throw "too deep"
  | _ + 1, sc, [] => pure (nullE, .null, sc)
  | n + 1, sc, s :: rest => do
    let last := rest.isEmpty
    -- A statement before the last is discarded.
    let trS (sc : Scope) : TM (FE × Kind) := if last then tr n sc true s else trD n sc s
    let (s', k, jumps) ← orElse (do let (s', k) ← trS sc; pure (s', k, false))
      fun why => do
        if why != "return outside tail position" then throw why
        let (s', k) ← trS (("%ret", .unknown) :: sc)
        pure (s', k, true)
    let sc' := declared sc s k
    let (r, kr, sc'') ← if last then pure (s', k, sc') else trStmtsRet n sc' rest
    if !jumps then
      return (if last then (s', k, sc') else (seqE s' r, kr, sc''))
    let v ← fresh "v"
    let x ← fresh "x"
    -- The value of a statement left by a `return`, which is never used: the last statement's
    -- is the result's type.
    let left : FE := if last then .deref (.var "%rv") else k.default
    let caught : FE := .tryE s' x (.ite (.deref (.var "%rf")) left (.throw (.var x)))
    let after : FE := if last then .var v else r
    pure (.letE v caught (.ite (.deref (.var "%rf")) (.deref (.var "%rv")) after), .unknown, sc'')

/-- A function literal: curried parameters, each a cell, and `recurse` a cell holding the
function. -/
def trFn : Nat → Scope → Core.FnDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, f => do
    for p in f.params do
      if p.default.isSome then throw "default arguments"
    -- A type parameter may shadow a class: a generic function's types say nothing of kinds.
    let kindOfTy (sc : Scope) := kindOfTy (if f.generic then [] else sc)
    let pks := f.params.map fun p => kindOfTy sc p.ty
    -- The kind of `recurse` needs the declared result.
    let declared : Kind := match f.ret with
      | some _ => .fn pks (kindOfTy sc f.ret)
      | none => .unknown
    -- A function body is not inside the loops and functions around it.
    let outer := sc.filter fun (x, _) => x != "%ret" && x != "%bk" && x != "%lrd"
    let sc' := (f.params.zip pks).reverse.map (fun (p, k) => (p.name, k)) ++
      f.params.map (fun p => (tyKey p.name, tyKind p.ty)) ++ ("recurse", declared) :: outer
    let retDefault : FE := match f.ret with
      | some _ => (kindOfTy sc f.ret).default
      | none => nullE
    let (body, kb) ← orElse (tr n sc' true f.body) fun why => do
      if why != "return outside tail position" then throw why
      -- An early `return` sets `%rf`, stores its value in `%rv`, and throws to the end of the
      -- statement of the body that contains it: the statements after it, and a self tail call
      -- among them, stay outside any handler.
      let b ← match f.body with
        | .block ds ss => do
          let (b, _, sc'') ← trStmtsRet n (ds.map (·, Kind.unknown) ++ declTypes ss ++ sc') ss
          pure (hoist sc'' ds b)
        | e => do
          let (b, _) ← tr n (("%ret", .unknown) :: sc') true e
          let x ← fresh "x"
          pure (.tryE b x (.ite (.deref (.var "%rf")) (.deref (.var "%rv")) (.throw (.var x))))
      pure (.letE "%rf" (.ref (.bool false)) (.letE "%rv" (.ref retDefault) b), Kind.unknown)
    let self ← fresh "self"
    let (body, kr) := widen f.ret (body, kb)
    let kr := match f.ret with
      | some _ => kindOfTy sc f.ret
      | none => kr
    let fk : Kind := .fn pks kr
    let body := .letE "recurse" (.var self) (f.params.foldr (fun p acc =>
      .letE p.name (.ref (widen p.ty (.var p.name, .unknown)).1) acc) body)
    let lam := match f.params with
      | [] => lamU body
      | ps => (ps.zip pks).foldr (fun (p, k) acc => .lam p.name k.annot acc) body
    pure (.letE self (.ref fk.default) (seqE (.assign (.var self) lam) (.deref (.var self))), fk)

/-- A call: a built-in, or a function applied to its arguments one at a time. -/
def trCall : Nat → Scope → CE → List Core.Arg → Core.Site → TM (FE × Kind)
  | 0, _, _, _, _ => throw "too deep"
  | n + 1, sc, callee, args, site => do
    if args.any (·.name.isSome) then throw "named arguments"
    let builtin := match callee with
      | .var x => if (sc.lookup x).isSome then none else Core.Builtin.ofName? x
      | _ => none
    match builtin with
    | some .print | some .println => do
      let mut pieces : Array FE := #[]
      for a in args do
        pieces := pieces ++ (← trPieces n sc a.value)
      let mut temps : Array (String × FE) := #[]
      let mut emits : Array FE := #[]
      for e in pieces do
        let t ← fresh "p"
        temps := temps.push (t, e)
        emits := emits.push (emit (← get).strOut (.var t))
      if builtin == some .println then
        emits := emits.push (emit (← get).strOut (.lit (.str "\n")))
      let body := emits.foldr seqE nullE
      pure (temps.foldr (fun (t, e) acc => .letE t e acc) body, .null)
    | some .assert => do
      match args with
      | [c] =>
        let (c', k) ← tr n sc false c.value
        let code ← msgCode s!"Assertion failed at line {site.line}: {site.argTexts.headD ""}"
        pure (.ite (← truth k c') (.bool true) (.throw (.exn code)), .bool)
      | [c, ⟨_, .lit (.str m)⟩] =>
        let (c', k) ← tr n sc false c.value
        let code ← msgCode m
        pure (.ite (← truth k c') (.bool true) (.throw (.exn code)), .bool)
      | _ => throw "assert with a computed message"
    | some .exception => do
      match args with
      | [⟨_, .lit (.str m)⟩] => pure (.exn (← msgCode m), .unknown)
      | _ => throw "exception with a computed message"
    | some .discard => do
      let mut body := nullE
      for a in args.reverse do
        let (a', _) ← tr n sc false a.value
        body := seqE a' body
      pure (body, .null)
    | none => do
      let (f, kf) ← tr n sc false callee
      -- Calling a class runs its constructor.
      let mut call := match kf with
        | .cls _ => .get f fCtor
        | _ => f
      -- A function of known kind takes its arguments widened to its parameters' kinds, and
      -- returns its result's.
      let pks := match kf with
        | .fn ps _ => if ps.length == args.length then ps.map some else args.map fun _ => none
        | _ => args.map fun _ => none
      for (a, pk) in args.zip pks do
        let a' ← tr n sc false a.value
        call := .app call (widenTo pk a').1
      if args.isEmpty then call := .app call nullE
      pure (call, match kf with
        | .cls _ => .obj
        | .fn ps r => if ps.length == args.length then r else .unknown
        | _ => .unknown)

/-- A class expression (`defineClass`): the class object with its static members (and an
enum's constants), then, for an `object`, its single instance. The constructor (`instantiate`)
allocates the instance, binds the parameters (member parameters to their slots, plain ones to
cells), runs the member definitions in order and the `init` block, and marks the instance
constructed, even when it throws. An interface's default methods, and an enum's methods, are
makers that bind `this` to the receiver they are read from. -/
def trClass : Nat → Scope → Core.ClassDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, c => do
    let classes := (← get).classes
    let isEnum := c.kind == .enum
    let isIface := c.kind == .iface
    -- The interfaces, read when the class is defined, and the defaults they provide.
    let mut parents : List (String × String × Nat) := []
    for p in c.parents do
      match sc.lookup p with
      | some (.cls kp) => parents := parents ++ [(← fresh "P", p, kp)]
      | _ => throw "interfaces"
    let mut inh : List (String × FE) := []
    for (pv, _, kp) in parents do
      let some pm := classes[kp]? | throw "interfaces"
      for (d, j) in pm.defaults.zipIdx do
        unless inh.any (·.1 == d) do inh := inh ++ [(d, .get (.var pv) (pm.defBase + j))]
    for p in c.params do
      if p.default.isSome then throw "default arguments"
    let layout := if isIface then [] else c.layout
    -- An interface's own defaults are function literals; it hides the defaults it redeclares.
    let ownDefaults ← if isIface then c.members.filterMapM fun m => do
        match m.value with
        | some (.fn f) => pure (some (m.name, f))
        | some _ => throw "interface default values"
        | none => pure none
      else pure []
    let ifaceInh := inh.filter fun (d, _) => !c.members.any (·.name == d)
    let classInh := inh.filter fun (d, _) => !layout.any (·.name == d)
    let constMembers := if isEnum then c.members.filter (!·.isMethod) else []
    let constants := constMembers.map (·.name)
    let nStatic := c.statics.length + constants.length
    let k := classes.size
    let inhNames : List String := if isIface then [] else classInh.map (·.1)
    let defNames : List String :=
      if isIface then ifaceInh.map (·.1) ++ ownDefaults.map (·.1) else []
    let parentInfo : List (String × Nat) := parents.map fun (pv, _, kp) => (pv, kp)
    let info : ClassMeta := ⟨c.name, c.kind, layout, inhNames, defNames, slotVal nStatic,
      parentInfo, constants, c.statics.map (·.name)⟩
    modify fun s => { s with classes := s.classes.push info }
    -- A class body is not inside the loops and functions around it.
    let outer := sc.filter fun (x, _) => x != "%ret" && x != "%bk"
    let inClass : Scope := ("$class", .cls k) :: outer
    let maker (f : Core.FnDef) : TM FE := do
      let t ← fresh "t"
      let (fn', _) ← tr n (("this", .obj) :: inClass) false (.fn f)
      pure (lamE t (.letE "this" (.ref (.var t)) fn'))
    let instSlots := layout.map fun m =>
      ({ name := m.name, priv := m.priv, mutable := m.mutable, isMethod := m.isMethod,
         bound := isEnum && m.isMethod, ty := m.ty } : Slot)
    let self : FE := .var "%self"
    let natives : List (String × FE) := if !isEnum then [] else
      (if layout.any (·.name == "toString") then [] else
        [("toString", lamE "%u" (.get self (slotVal 0)))]) ++
      (if layout.any (·.name == "compareTo") then [] else
        [("compareTo", lamE "%ca" (.bin .sub (.get self (slotVal 1))
          (.get (.var "%ca") (slotVal 1))))])
    let inherited := classInh.map fun (d, src) => (d, (.app src self : FE))
    let getI ← getDispatch instSlots [] (natives ++ inherited)
    let setI ← setDispatch instSlots (c.kind == .record) (classInh.map (·.1))
    let kinds := layout.map fun m => if m.isMethod then none else some (kindOfTy outer m.ty)
    let eqI ← eqDispatch (c.kind == .record) kinds
    let cid ← fresh "cid"
    let ctor ← if isIface || isEnum then pure nullE else do
      let o ← fresh "o"
      let slot (name : String) : Option Nat := (layout.zipIdx.find? (·.1.name == name)).map (·.2)
      let initSlot (i : Nat) (v : FE) : FE :=
        seqE (.set (.var o) (slotVal i) v) (.set (.var o) (slotDef i) (.bool true))
      let mut scope : Scope := ("this", .obj) :: inClass
      let mut binders : List String := []
      let mut steps : Array (FE → FE) := #[]
      for p in c.params do
        let a ← fresh "a"
        binders := binders ++ [a]
        let av := (widen p.ty (.var a, .unknown)).1
        if c.kind == .record || p.member.isSome then
          let some i := slot p.name | throw s!"no slot for {p.name}"
          steps := steps.push (seqE (initSlot i av))
        else if p.name != "_" then
          steps := steps.push (.letE p.name (.ref av))
          scope := (p.name, kindOfTy outer p.ty) :: (tyKey p.name, tyKind p.ty) :: scope
      for m in c.members do
        match m.value with
        | some e =>
          let some i := slot m.name | throw s!"no slot for {m.name}"
          let (v, _) := widen m.ty (← tr n scope false e)
          steps := steps.push (seqE (initSlot i v))
        | none => pure ()
      let initB ← match c.init with
        | some b => do let (b', _) ← tr n scope false b; pure (seqE b' nullE)
        | none => pure nullE
      let body := steps.foldr (fun st acc => st acc) initB
      let x ← fresh "x"
      let id ← fresh "id"
      let done : FE := .set (.var o) fInit (.bool false)
      let newE : FE := .new .mutShared (2 * k + 1)
        (newFields getI setI eqI true nullE (.var id) (.var cid) (undefSlots instSlots.length))
      let ctorBody : FE := withId id (.letE o newE (.letE "this" (.ref (.var o))
        (seqE (.tryE body x (seqE done (.throw (.var x)))) (seqE done (.var o)))))
      pure (match binders with
        | [] => lamE "%u" ctorBody
        | _ => binders.foldr lamE ctorBody)
    -- The class object: statics, then an enum's constants, then an interface's default makers.
    let cv ← fresh "C"
    let staticSlots := c.statics.map fun m =>
      ({ name := m.name, priv := m.priv, mutable := m.mutable, isMethod := m.isMethod,
         ty := m.ty } : Slot)
    let constSlots := constants.map fun nm =>
      ({ name := nm, priv := false, mutable := false, isMethod := false, constant := true } : Slot)
    -- An enum's constants, in order: an alias names an earlier one; a value-backed enum's value
    -- is evaluated with the earlier constants in scope, and throws `Duplicate enum value` when
    -- it equals an earlier one (`Operators.structuralEqual`).
    let mut created : Array (FE → FE) := #[]
    let mut canonical : List Nat := []
    let mut ordinal : Int := 0
    let mut constScope : Scope := []
    let cvE : FE := .var cv
    let valueOf (j : Nat) : FE := .get (.get cvE (slotVal (c.statics.length + j))) (slotVal 2)
    let dupCode ← msgCode "Duplicate enum value: "
    for (m, j) in constMembers.zipIdx do
      let target := match m.value with
        | some (.var t) => if constants.take j |>.contains t then some t else none
        | _ => none
      let cst ← fresh "k"
      let make : FE → FE ← match target with
        | some t => pure (fun (rest : FE) => .letE cst (.deref (.var t)) rest)
        | none => do
          let vscope : Scope := ("this", .cls k) :: constScope ++ inClass
          let val : Option (FE × Kind) ← if c.valued then
              match m.value with
              | some e => some <$> tr n vscope false e
              | none => throw "an enum constant without a value"
            else pure none
          let vv ← fresh "v"
          let mut methods : List FE := []
          for mm in c.members do
            if mm.isMethod then
              match mm.value with
              | some (.fn f) => methods := methods ++ [← maker f]
              | _ => throw "enum methods"
          let valE : List FE := if val.isSome then [.var vv] else []
          let slots := ([(.lit (.str m.name) : FE), .int ordinal] ++ valE ++ methods).map (·, true)
          ordinal := ordinal + 1
          let id ← fresh "id"
          let mk : FE := withId id (.letE cst (.new .constShared (2 * k + 1)
            (newFields getI setI eqI false nullE (.var id) (.var cid) slots)) (.var cst))
          match val with
          | none => pure (fun (rest : FE) => .letE cst mk rest)
          | some (ve, _) =>
            let dupE : FE :=
              .throw (.new .constShared 0 (.cons (.int dupCode) (.cons (.var vv) .nil)))
            let checked := canonical.foldr (fun i acc =>
              .ite (totalEq (.var vv) (valueOf i)) dupE acc) mk
            canonical := canonical ++ [j]
            pure (fun (rest : FE) => .letE vv ve (.letE cst checked rest))
      let i := c.statics.length + j
      let record : FE := seqE (.set cvE (slotVal i) (.var cst))
        (.set cvE (slotDef i) (.bool true))
      created := created.push fun rest =>
        make (seqE record (.letE m.name (.ref (.var cst)) rest))
      constScope := (m.name, .obj) :: constScope
    -- `fromValue(v)`: the first constant whose value equals `v`, or `null`.
    let fromValue ← if isEnum && c.valued then do
        let mut body : FE := nullE
        for j in canonical.reverse do
          let cj : FE := .get self (slotVal (c.statics.length + j))
          body := .ite (totalEq (.var "%fv") (.get cj (slotVal 2))) cj body
        pure [("fromValue", lamE "%fv" body)]
      else pure []
    let makers ← if isIface then do
        let own ← ownDefaults.mapM fun (_, f) => maker f
        pure (ifaceInh.map (·.2) ++ own)
      else pure []
    let newC : FE := .new .mutShared (2 * k + 2) (newFields
      (← getDispatch (staticSlots ++ constSlots) fromValue []) (← setDispatch staticSlots false)
      (← eqDispatch false []) false (if c.kind == .object then nullE else ctor) (.var cid)
      (.var cid) (undefSlots nStatic) makers)
    let sscope : Scope := ("this", .cls k) :: constScope ++ inClass
    let mut statics : Array FE := #[]
    for (m, i) in c.statics.zipIdx do
      match m.value with
      | some e =>
        let (v, _) := widen m.ty (← tr n sscope false e)
        statics := statics.push
          (seqE (.set (.var cv) (slotVal i) v) (.set (.var cv) (slotDef i) (.bool true)))
      | none => pure ()
    let result : FE := if c.kind == .object then .app ctor nullE else .var cv
    let kind : Kind := if c.kind == .object then .unknown else .cls k
    let body := created.foldr (fun mk acc => mk acc) (statics.foldr seqE result)
    let defn := withId cid (.letE cv newC (.letE "this" (.ref (.var cv)) body))
    pure (parents.foldr (fun (pv, p, _) acc => .letE pv (.deref (.var p)) acc) defn, kind)

/-- The pieces a printed argument prints, in order: a concatenation with a string literal prints
its operands one after the other, so that an instance among them is rendered by the decoder. -/
def trPieces : Nat → Scope → CE → TM (Array FE)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, e =>
    -- A printed value; string output needs a scalar.
    let piece : TM (Array FE) := do
      let (e', k) ← tr n sc false e
      if (← get).strOut && k.sk?.isNone then throw chainMsg
      pure #[e']
    match e with
    | .binary .add a b =>
      if isStr n a then do
        pure ((← trPieces n sc a) ++ (← trPieces n sc b))
      else piece
    | _ => piece

end

/-- A translated program, with the tables that decode its output and exceptions. -/
structure Program where
  term : FE
  messages : Array String
  opaques : Array String
  classes : Array ClassMeta

def translate (prog : CE) (fuel : Nat := 100000) : Except String Program := do
  -- String output first, then an object chain if a printed value is not a scalar.
  let first := (trD fuel [] prog).run {}
  let ((e, _), st) ← match first with
    | .error why =>
      if why == chainMsg then (trD fuel [] prog).run { strOut := false } else first
    | .ok r => pure r
  let out : FE := if st.strOut then .lit (.str "") else nullE
  pure { term := .letE outVar (.ref out) (.letE oidVar (.ref (.int 0)) e),
         messages := st.messages, opaques := st.opaques,
         classes := st.classes }

/-! ### Running the translation -/

/-- `String.valueOf` of a Featherweight value of the fragment, as Babble Core's `showV` renders
it: a class by its name, an enum constant by its name, and a record without a `toString` member
by its public fields. -/
def render (p : Program) (μ : AHeap) : Nat → FE → Option String
  | 0, _ => none
  | f + 1, v =>
    match v with
    | .int i => some (toString i)
    | .bool b => some (if b then "true" else "false")
    | .lit (.long i) => some (toString i)
    | .lit (.double d) => some (Core.Double.toJavaString d)
    | .lit (.str s) => some s
    | .exn c => if c = -1 then some "null" else none
    | .loc l =>
      match μ[l]? with
      | some (.obj _ c fs) => do
        if c = 0 then none
        let m ← p.classes[(c - 1) / 2]?
        if m.name.isEmpty then none
        if c % 2 = 0 then
          return (if m.kind == .iface then "interface " else "class ") ++ m.name
        if m.layout.any (·.name == "toString") || m.inherited.contains "toString" then none
        if m.kind == .enum then return ← render p μ f (← fs[slotVal 0]?)
        if m.kind != .record then none
        let mut fields : List String := []
        for (mi, i) in m.layout.zipIdx do
          if !mi.isMethod && !mi.priv then
            let .bool true ← fs[slotDef i]? | none
            let fv ← fs[slotVal i]?
            fields := fields ++ [mi.name ++ ": " ++ (← render p μ f fv)]
        return m.name ++ "(" ++ ", ".intercalate fields ++ ")"
      | _ => none
    | _ => none

/-- The standard output a heap records at location 0: a string, or pieces chained from there,
oldest first. -/
def output (p : Program) (μ : AHeap) : Option String := Id.run do
  let some (HObj.cell v) := μ[0]? | return none
  if let .lit (.str s) := v then return some s
  let mut cur := v
  let mut pieces : List String := []
  for _ in [0:μ.size + 1] do
    match cur with
    | .loc l =>
      match μ[l]? with
      | some (.obj _ _ [payload, next]) =>
        match render p μ 1000 payload with
        | some s => pieces := s :: pieces
        | none => return none
        cur := next
      | _ => return none
    | .exn c => if c = -1 then return some (String.join pieces) else return none
    | _ => return none
  return none

/-- The message of a thrown message with an operand (`Duplicate enum value: 1`): an object of
class 0 holding the code of the message's prefix and the operand. -/
def operandMessage (p : Program) (μ : AHeap) : FE → Option String
  | .loc l => do
    let some (.obj _ 0 [.int c, x]) := μ[l]? | none
    let m ← p.messages[c.toNat]?
    pure (m ++ (← render p μ 1000 x))
  | _ => none

/-- The class table of a translated program: none yet, so a program with objects is not typed. -/
def Program.classTable (_ : Program) : ClassTable := fun _ => none

/-- Whether the checker types the translated term, closed and outside any region. -/
def Program.typed (p : Program) : Bool := (tc p.classTable Ctx.empty p.term none).isSome

/-- A short rendering of a type, for diagnostics. -/
def tyBrief : Ty → String
  | .int => "int"
  | .bool => "bool"
  | .prim .long => "long"
  | .prim .double => "double"
  | .prim .string => "string"
  | .exn => "exn"
  | .fn _ a r => s!"({tyBrief a} -> {tyBrief r})"
  | .ref t => s!"ref {tyBrief t}"
  | .rref t => s!"rref {tyBrief t}"
  | .cls _ c => s!"cls {c}"

/-- A short rendering of a term, `d` levels deep, for diagnostics. -/
def brief : Nat → FE → String
  | 0, _ => "…"
  | d + 1, e =>
    let b := brief d
    match e with
    | .var x => x
    | .int n => toString n
    | .bool v => toString v
    | .lit (.long n) => s!"{n}L"
    | .lit (.double f) => toString f
    | .lit (.str s) => s!"\"{s}\""
    | .exn c => s!"exn {c}"
    | .loc l => s!"loc {l}"
    | .bin op x y => s!"({b x} {repr op} {b y})"
    | .ite c t f => s!"(if {b c} then {b t} else {b f})"
    | .lam x a body => s!"(fn {x}: {tyBrief a} => {b body})"
    | .app f x => s!"({b f} {b x})"
    | .letE x v body => s!"(let {x} = {b v}; {b body})"
    | .ref x => s!"ref {b x}"
    | .deref x => s!"!{b x}"
    | .assign r v => s!"({b r} := {b v})"
    | .new _ c _ => s!"new {c}"
    | .get x i => s!"{b x}.{i}"
    | .set x i v => s!"({b x}.{i} := {b v})"
    | .throw x => s!"throw {b x}"
    | .tryE x y h => s!"(try {b x} catch {y} => {b h})"
    | .view x => s!"view {b x}"
    | _ => "freeze…"

/-- Why the checker rejects `e` under `Γ` against `exp`: the innermost subterm it rejects
although it accepts that subterm's own subterms, with their types. A diagnostic only; it
follows `tc`'s modes and contexts loosely. -/
def blame (CT : ClassTable) : Nat → Ctx → FE → Option Ty → Option String
  | 0, _, _, _ => none
  | n + 1, Γ, e, exp =>
    if (tc CT Γ e exp).isSome then none else
    let inf (x : FE) := tc CT Γ x none
    let kids : List (Ctx × FE × Option Ty) := match e, exp with
      | .bin _ x y, _ => [(Γ, x, none), (Γ, y, none)]
      | .ite c t f, _ => [(Γ, c, some .bool), (Γ, t, exp), (Γ, f, exp.orElse fun _ => inf t)]
      | .lam x a body, some (.fn _ _ r) => [(Γ.noMu.ext x a, body, some r)]
      | .lam x a body, _ => [(Γ.noMu.ext x a, body, none)]
      | .app f x, _ => [(Γ, f, none)] ++ match inf f with
        | some (.fn _ a _) => [(Γ, x, some a)]
        | _ => [(Γ, x, none)]
      | .letE x v body, _ =>
        [(Γ, v, none)] ++ match inf v with
          | some t => [(Γ.ext x t, body, exp)]
          | none => []
      | .ref x, some (.ref t) => [(Γ, x, some t)]
      | .assign r v, _ => [(Γ, r, none)] ++ match inf r with
        | some (.ref t) => [(Γ, v, some t)]
        | _ => [(Γ, v, none)]
      | .ref x, _ | .deref x, _ | .view x, _ | .get x _, _ => [(Γ, x, none)]
      | .throw x, _ => [(Γ, x, some .exn)]
      | .set r _ v, _ => [(Γ, r, none), (Γ, v, none)]
      | .tryE x y h, _ => [(Γ, x, exp), (Γ.ext y .exn, h, exp.orElse fun _ => inf x)]
      | _, _ => []
    match kids.findSome? (fun (Γ', x, ex) => blame CT n Γ' x ex) with
    | some why => some why
    | none =>
      let sh (o : Option Ty) := (o.map tyBrief).getD "?"
      let tys := ", ".intercalate (kids.map fun (Γ', x, _) => sh (tc CT Γ' x none))
      some s!"{brief 4 e} [{tys}] against {sh exp}"

/-- Why the translation of `src` is not well typed, if it translates. -/
def untypedWhy (src : String) : String :=
  match Core.parseProgram src with
  | .error _ => "parse error"
  | .ok prog =>
    match translate prog with
    | .error why => why
    | .ok p => (blame p.classTable 10000 Ctx.empty p.term none).getD "typed"

/-- How a run of the translation ends, in Babble Core's terms. -/
inductive Ending where
  | ok
  | uncaught (msg : String)
  /-- Featherweight cannot judge: it is stuck, out of fuel, or printed what it cannot render. -/
  | cannot (why : String)

/-- The redex of a stuck term: its first operand, in evaluation order, that is not a value. -/
def focus : Nat → FE → FE
  | 0, e => e
  | k + 1, e =>
    let first (es : List FE) : FE :=
      match es.find? (fun x => !x.isValue) with
      | some x => focus k x
      | none => e
    match e with
    | .bin _ a b => first [a, b]
    | .ite c _ _ => first [c]
    | .app f a => first [f, a]
    | .letE _ v _ => first [v]
    | .ref a | .deref a | .throw a | .view a | .freezeObj a | .get a _ => first [a]
    | .assign r v | .set r _ v => first [r, v]
    | .new _ _ args => first args.toList
    | .tryE b _ _ | .freezing _ b => first [b]
    | e => e

/-- The operands of a redex. -/
def operands : FE → List FE
  | .bin _ a b | .app a b | .assign a b | .set a _ b => [a, b]
  | .ite c _ _ | .ref c | .deref c | .throw c | .view c | .freezeObj c | .get c _ => [c]
  | .new _ _ args => args.toList
  | _ => []

def describe : FE → String
  | .var x => s!"free variable {x}"
  | .bin .. => "an operator on operands outside its types"
  | .ite .. => "a condition that is not a boolean"
  | .app .. => "a call of a non-function"
  | .throw .. => "a throw of a non-exception"
  | _ => "a term with no step"

/-- The depth of a term's evaluation position: what a step costs. -/
def evalDepth : Nat → FE → Nat
  | 0, _ => 0
  | k + 1, e =>
    let first (es : List FE) : Nat :=
      match es.find? (fun x => !x.isValue) with
      | some x => evalDepth k x + 1
      | none => 1
    match e with
    | .bin _ a b => first [a, b]
    | .ite c _ _ => first [c]
    | .app f a => first [f, a]
    | .letE _ v _ => first [v]
    | .ref a | .deref a | .throw a | .view a | .freezeObj a | .get a _ => first [a]
    | .assign r v | .set r _ v => first [r, v]
    | .new _ _ args => first args.toList
    | .tryE b _ _ | .freezing _ b => first [b]
    | _ => 1

/-- Run in chunks of `chunk` steps, until `fuel` steps or `work` (steps times the depth of the
evaluation position, what stepping costs) run out. -/
def runChunks (chunk : Nat) : Nat → Nat → AHeap → FE → Outcome
  | 0, _, μ, e => .outOfFuel μ e
  | n + 1, work, μ, e =>
    match eval chunk μ e with
    | .outOfFuel μ' e' =>
      let cost := chunk * evalDepth 100000 e'
      if cost ≥ work then .outOfFuel μ' e' else runChunks chunk n (work - cost) μ' e'
    | r => r

/-- The work bound of a differential run, in steps times evaluation depth. -/
def defaultWork : Nat := 150000000

/-- Run a translated program: its standard output and how it ended. -/
def runProgram (p : Program) (fuel : Nat) : String × Ending :=
  match runChunks 10000 (fuel / 10000 + 1) defaultWork #[] p.term with
  | .value μ _ =>
    match output p μ with
    | some out => (out, .ok)
    | none => ("", .cannot "output Featherweight cannot render")
  | .thrown μ v =>
    match output p μ with
    | some out =>
      match operandMessage p μ v with
      | some msg => (out, .uncaught msg)
      | none =>
      match v with
      | .exn c =>
        match p.messages[c.toNat]? with
        | some m => if c ≥ 0 then (out, .uncaught m) else (out, .cannot "a thrown null")
        | none => (out, .cannot "an unknown exception code")
      | _ => (out, .cannot "a thrown non-exception")
    | none => ("", .cannot "output Featherweight cannot render")
  | .stuck e =>
    let rec head : Nat → FE → FE
      | 0, e => e
      | k + 1, e => match e with
        | .tryE b _ _ => head k b
        | .freezing _ b => head k b
        | e => e
    let r := focus 100000 (head 1000 e)
    let opaqueWhy := (operands r).findSome? fun
      | .exn c => if c ≤ -2 then p.opaques[(-2 - c).toNat]? else none
      | _ => none
    match opaqueWhy with
    | some why => ("", .cannot s!"uses an opaque value: {why}")
    | none => ("", .cannot s!"stuck on {describe r}")
  | .outOfFuel .. => ("", .cannot "out of fuel")

/-- The verdict of a differential run. -/
inductive Verdict where
  /-- The two agree; `typed` when the checker types the translated term, which type safety then
  covers. -/
  | agree (typed : Bool)
  | disagree (why : String)
  | skip (reason : String)

/-- The default step bound of a differential run. -/
def defaultFuel : Nat := 30000000

/-- Run a program in Featherweight and compare with Babble Core's standard output `coreOut`
and outcome `core`. -/
def compare (src : String) (coreOut : String) (core : Core.Outcome)
    (fuel : Nat := defaultFuel) : Verdict :=
  match core with
  | .uncaught "Stack overflow" => .skip "Babble Core overflows its stack"
  | .ok _ | .uncaught _ =>
    match Core.parseProgram src with
    | .error _ => .skip "parse error"
    | .ok prog =>
      match translate prog with
      | .error why => .skip s!"outside the fragment: {why}"
      | .ok p =>
        let (out, ending) := runProgram p fuel
        match ending with
        | .cannot why =>
          if why.startsWith "uses an opaque value: " then
            .skip s!"outside the fragment: {(why.drop "uses an opaque value: ".length).toString}"
          else .skip s!"Featherweight {why}"
        | .ok =>
          match core with
          | .ok _ =>
            if out == coreOut then .agree (p.typed)
            else .disagree s!"stdout: Featherweight <{out}>, Babble Core <{coreOut}>"
          | .uncaught m =>
            .disagree s!"Featherweight succeeded (stdout <{out}>), Babble Core threw <{m}>"
          | _ => .skip "unreachable"
        | .uncaught m =>
          match core with
          | .uncaught m' =>
            if m != m' then .disagree s!"exception: Featherweight <{m}>, Babble Core <{m'}>"
            else if out != coreOut then
              .disagree s!"stdout: Featherweight <{out}>, Babble Core <{coreOut}>"
            else .agree (p.typed)
          | _ => .disagree s!"Featherweight threw <{m}>, Babble Core succeeded"
  | _ => .skip "Babble Core does not finish"

end BabbleFormal.Featherweight.FromCore
