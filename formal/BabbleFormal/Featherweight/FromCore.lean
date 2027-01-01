/-
  BabbleFormal.Featherweight.FromCore
  From Babble Core to Featherweight Babble (`BIP046-I3`): a translation of the fragment the two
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

  Classes and records are typed too when their members are resolved statically: an instance of
  the `k`-th class is an object of Featherweight class `2k+1` whose fields are its identity, a flag
  set while its constructor runs, then each member's value and a flag set once its definition
  has run; the class table gives each field the type of its member's kind. The class is its
  constructor, or, with static members, an object of class `2k+2` holding the constructor and the
  static members the same way. A member access on a receiver whose class is known reads or writes
  the field in place, with Babble Core's run-time checks; inside its definition, a class's name
  is bound to its constructor, its class object or, for a singleton object, its instance. A slot
  that holds an instance starts with a placeholder instance whose members are all undefined.

  Interfaces are typed the same way. A value of the `i`-th interface is a view (`viewOf`), an
  object of class `2i+1` holding its instance's identity and a getter of each of the interface's
  members, which reads the member from the instance when called: dispatch stays dynamic and the
  run-time checks run where Babble Core runs them. An instance, or a view of an extending
  interface, becomes a view wherever a value meets an interface-typed position (`coerce`,
  `trAt`). The interface is an object of class `2i+2` holding its statics and a maker of each of
  its own default methods, created where it is defined: a maker takes a view of the receiver and
  returns the method with `this` bound to it. A class fills a slot of each default method it
  inherits with its maker applied to a view of the instance, and `super.m()` applies the maker
  of the interface that provides `m` to a view of `this`. A function or a variable of unknown
  kind never receives an instance of a class with interfaces, which it might expect as a view.

  Enums are typed the same way (`trEnumS`). A constant of the `k`-th enum is an instance of class
  `2k+1` holding its name, ordinal, value and methods, and the enum is an object of class `2k+2`
  holding its statics and then each constant, aliases included. Its methods are makers applied
  to each constant. Its values must be literals, so that the translation finds duplicates
  itself, and a `fromValue` or `valueOf` compared with a constant compares ordinals (`trLookup`).

  When a member's receiver is not statically known, when an enum's values are computed at run
  time, or when a class is used as a value, the whole program is translated again with the
  dispatchers below, untyped. A definition that has no effect and that the static translation
  cannot type (an interface or a class whose members have no types, or one outside the fragment)
  is dead until it is used: it translates to nothing.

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
  translation rejects is outside the shared fragment: safe navigation, typed `catch` clauses, and a
  function with default arguments called as a value (`TState.underApplied`). A concatenation of a string and an instance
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
  /-- An instance of the `k`-th class, whose objects the translation lays out statically. -/
  | inst (k : Nat)
  /-- The `k`-th class, laid out statically: its constructor, of parameters of kinds `ps`. -/
  | ctor (k : Nat) (ps : List Kind)
  /-- The `k`-th class, laid out statically with static members: an object holding its
  constructor, of parameters of kinds `ps`, and its static slots. -/
  | klass (k : Nat) (ps : List Kind)
  /-- A definition without effect that statically laid-out objects cannot use (an interface):
  `null` until something uses it, which restarts the translation with dispatchers. -/
  | dead
  /-- A value of the `i`-th class, an interface laid out statically: a view of an instance, an
  object holding its identity and a getter of each of the interface's members. -/
  | view (i : Nat)
  /-- The `i`-th class, an interface laid out statically: an object holding a maker of each of
  its own default methods, which takes a view of the receiver. -/
  | iface (i : Nat)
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
  | .exn | .null | .dead => some .exn
  | .fn ps r => do
    let r' ← r.toTy?
    if ps.isEmpty then pure (.fn .constBorrowed .exn r') else
    ps.attach.foldr (fun ⟨p, _⟩ acc => do pure (.fn .constBorrowed (← p.toTy?) (← acc)))
      (pure r')
  | .inst k | .view k => some (.cls .mutShared (2 * k + 1))
  | .klass k _ | .iface k => some (.cls .mutShared (2 * k + 2))
  | .ctor k ps => do
    let r' : Ty := .cls .mutShared (2 * k + 1)
    if ps.isEmpty then pure (.fn .constBorrowed .exn r') else
    ps.attach.foldr (fun ⟨p, _⟩ acc => do pure (.fn .constBorrowed (← p.toTy?) (← acc)))
      (pure r')
  | _ => none

/-- The annotation of a parameter of kind `k`: its type, or `int` when it is unknown (the term
is then not well typed, which only the checker sees). -/
def Kind.annot (k : Kind) : Ty := k.toTy?.getD .int

/-- Whether a kind has a value that is well typed at it: scalars, `null`, and functions. -/
def Kind.hasDefault : Kind → Bool
  | .int | .bool | .long | .double | .string | .exn | .null | .dead | .fn .. | .ctor .. => true
  | _ => false

/-- `e` ascribed type `t`: the identity on `t` applied to it, which the checker types by checking
`e` against `t`. -/
def asc (t : Ty) (e : FE) : FE := .app (.lam "%a" t (.var "%a")) e

/-- A default function of parameters `ps` returning `r`, whose own default is `rd`: it returns
`rd`, each of its curried layers viewed `const borrowed`, or, when `r` has no well-typed value,
throws, ascribed its type. -/
def fnDefault (ps : List Kind) (r : Kind) (rd : FE) : FE :=
  let lams (body : FE) : FE := match ps with
    | [] => .view (.lam "%u" .exn body)
    | _ => ps.foldr (fun p acc => .view (.lam "%d" p.annot acc)) body
  if r.hasDefault then lams rd else
  match (Kind.fn ps r).toTy? with
  | some t =>
    let bare : FE := match ps with
      | [] => .lam "%u" .exn (.throw (.exn (-1)))
      | _ => ps.foldr (fun p acc => .lam "%d" p.annot acc) (.throw (.exn (-1)))
    asc t bare
  | none => lams rd

/-- A value of kind `k` that a cell may hold until it is written: Babble Core never reads a
variable before its definition writes it. A function's is a function returning its result's
default (`fnDefault`). -/
def Kind.default : Kind → FE
  | .int => .int 0
  | .bool => .bool false
  | .long => .lit (.long 0)
  | .double => .lit (.double 0.0)
  | .string => .lit (.str "")
  | .fn ps r => fnDefault ps r r.default
  | .ctor k ps => fnDefault ps (.inst k) (.exn (-1))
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

/-- An instance. -/
def Kind.isObj : Kind → Bool
  | .obj | .inst _ | .view _ => true
  | _ => false

/-- Whether a value of kind `k` holds a view, or is a function that takes or returns one. -/
def Kind.hasView : Kind → Bool
  | .view _ => true
  | .fn ps r => ps.attach.any (fun ⟨p, _⟩ => p.hasView) || r.hasView
  | _ => false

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
  /-- The static members of a statically laid-out class. -/
  staticLayout : List Core.MemberInfo := []

/-- What the static translation knows of the interfaces of a class, or of an interface. -/
structure ObjS where
  /-- The interfaces it implements (an interface: extends), by class index. -/
  parents : List Nat := []
  /-- An interface's members, its own then its parents', with their kinds: the fields of its
  views after the identity. -/
  members : List (String × Kind) := []
  /-- An interface's own members. -/
  own : List String := []
  /-- An interface's own default methods: the fields of its object. -/
  defaults : List String := []
  /-- A class's inherited default methods, with the interface that provides each. -/
  inherited : List (String × Nat) := []
  /-- An enum's constants by name, aliases included, with their ordinals. -/
  byName : List (String × Nat) := []
  /-- A valued enum's values, a literal for each constant in ordinal order. -/
  values : List Core.Value := []
  deriving Inhabited

/-- What a call needs beyond its callee's kind: the parameters' names and default values. -/
inductive SigKey where
  /-- A function literal that initializes a `def` of this name. -/
  | fn (name : String)
  /-- The constructor of a class. -/
  | ctor (k : Nat)
  /-- A method of a class. -/
  | meth (k : Nat) (name : String)
  deriving BEq, Repr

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
  /-- Whether objects are laid out statically (see *Statically laid-out objects*). -/
  staticObj : Bool := false
  /-- The kind of each member slot of each statically laid-out class. -/
  slotKinds : Array (Array Kind) := #[]
  /-- The kind of each static slot of each statically laid-out class. -/
  staticKinds : Array (Array Kind) := #[]
  /-- The class table of the statically laid-out classes whose slots all have types. -/
  table : Array (Nat × List Field) := #[]
  /-- Whether a statically laid-out class whose slots do not all have types is dead. -/
  deadUntyped : Bool := false
  /-- The interfaces of each statically laid-out class, or the members of an interface. -/
  objInfo : Array ObjS := #[]
  /-- The parameters of the functions, constructors and methods a call can name. -/
  sigs : List (SigKey × List Core.Param) := []
  /-- The method the last translated member access reads. -/
  lastMeth : Option SigKey := none
  /-- The parameters of the function being translated, which `recurse` calls. -/
  selfParams : Option (List Core.Param) := none
  /-- For each function with default arguments, the name it is called by (`.m` for a method) if it
  has one, and how many arguments it needs and takes. -/
  defaulted : List (Option String × Nat × Nat) := []
  /-- The names used as values rather than called. -/
  escaped : List String := []
  /-- The calls whose callee's parameters are unknown: the callee's name, if it is one, and the
  number of arguments. -/
  blindCalls : List (Option String × Nat) := []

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

/-- Why a translation with statically laid-out objects restarts with dispatchers. -/
def dynMsg : String := "%dynamic"

/-- Restart with dispatchers, for the reason `why`. -/
def dyn (why : String) : TM α := throw (dynMsg ++ ": " ++ why)

/-- Translate with `act`, or, if it fails, roll back and run `alt` with the reason. A restart
with an object chain or with dispatchers is not a failure that `alt` handles. -/
def orElse (act : TM α) (alt : String → TM α) : TM α := do
  let st ← get
  match act.run st with
  | .ok (r, st') => set st'; pure r
  | .error why => if why == chainMsg || why.startsWith dynMsg then throw why else alt why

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
  | .bool | .unknown | .cls _ | .obj | .inst _ | .view _ => pure e
  | .null | .exn | .dead => throw "a condition on null"
  | .fn .. | .ctor .. | .klass .. | .iface _ => throw "a condition on a function"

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

/-- The scope entry that tells that a name still means the function literal that initialized it:
an entry of the name itself above it shadows it. -/
def sigEntry (name : String) : String := "%sig:" ++ name

/-- Record the parameters of a function, and whether it can be called with fewer arguments. -/
def addSig (key : SigKey) (ps : List Core.Param) : TM Unit := do
  let same (qs : List Core.Param) : Bool := (repr qs).pretty == (repr ps).pretty
  if (← get).sigs.any fun (k, qs) => k == key && same qs then return
  modify fun s => { s with sigs := (key, ps) :: s.sigs }

def addDefaulted (name : Option String) (ps : List Core.Param) : TM Unit := do
  if ps.any (·.default.isSome) then
    let need := (ps.filter (·.default.isNone)).length
    modify fun s => { s with defaulted := (name, need, ps.length) :: s.defaulted }

/-- `addDefaulted` of the methods among `ms`. -/
def addDefaultedMembers (ms : List Core.Member) : TM Unit := do
  for m in ms do
    if let some (.fn f) := m.value then addDefaulted (some ("." ++ m.name)) f.params

/-- `c` with each method's literal named as a call names it, for `TState.defaulted`. -/
def nameMethods (c : Core.ClassDef) : Core.ClassDef :=
  let name (m : Core.Member) : Core.Member :=
    match m.value with
    | some (.fn f) => if m.mutable then m else { m with value := some (.fn { f with name := "." ++ m.name }) }
    | _ => m
  { c with members := c.members.map name, statics := c.statics.map name }

/-- Whether a call of a function with default arguments may have been translated without them. -/
def TState.underApplied (s : TState) : Bool :=
  s.defaulted.any fun (name, need, total) =>
    let hidden := name.all s.escaped.contains
    s.blindCalls.any fun (callee, a) =>
      need ≤ a && a < total && (hidden || (callee.isSome && callee == name))

/-- Record that the name `x` is used as a value. -/
def escape (x : String) : TM Unit := modify fun s => { s with escaped := x :: s.escaped }

/-- The methods that operators call (`BinOp.method?`). -/
def implicitMethods : List String :=
  ([.add, .sub, .mul, .div, .floorDiv, .mod, .bitAnd, .bitOr, .bitXor, .shl, .shr, .ushr] :
    List Core.BinOp).filterMap (·.method?)

/-- Record the parameters of a class's constructor and methods. -/
def addClassSigs (k : Nat) (c : Core.ClassDef) : TM Unit := do
  let ps : List Core.Param := c.params.map fun p => { name := p.name, ty := p.ty, default := p.default }
  addSig (.ctor k) ps
  addDefaulted (some c.name) ps
  addDefaultedMembers c.members
  addDefaultedMembers c.statics
  for m in c.members do
    if let some (.fn f) := m.value then
      if !m.mutable then addSig (.meth k m.name) f.params
      -- These are also called without naming them, with the arguments they need.
      if f.params.any (·.default.isSome) && (m.name == "toString" || m.name == "compareTo" ||
          implicitMethods.contains m.name) then
        throw "default arguments of an operator method"

/-- The parameters recorded for `key`, unless two functions share it. -/
def sigOf (key : SigKey) : TM (Option (List Core.Param)) := do
  match (← get).sigs.filter (·.1 == key) with
  | [(_, ps)] => pure (some ps)
  | _ => pure none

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
    | some (.ctor k _) | some (.klass k _) => .inst k
    | some (.iface i) => .view i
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

/-- Whether `e` may mention the variable `x` of its enclosing scope: reads, writes and
declarations of `x`, outside the parameters, blocks, loops, handlers and classes that bind their
own `x`. It answers `true` when it runs out of fuel. -/
def mentions (x : String) : Nat → CE → Bool
  | 0, _ => true
  | n + 1, e =>
    let m := mentions x n
    let fnM (f : Core.FnDef) : Bool :=
      f.params.any (fun p => p.default.any m) || (!f.params.any (·.name == x) && m f.body)
    match e with
    | .lit _ | .recurse | .cont => false
    | .var y => y == x
    | .decl _ y _ v => y == x || v.any m
    | .assign y _ v => y == x || m v
    | .unary _ a | .ret a | .throw a | .member a _ _ => m a
    | .binary _ a b | .and a b | .or a b | .range a b _ | .nullCoalesce a b | .isIn a b _ | .while a b
    | .setMember a _ _ b => m a || m b
    | .ite c t el => m c || m t || el.any m
    | .forIn y it b => m it || (y != x && m b)
    -- A block that declares `x` has its own `x`, hoisted over the whole block.
    | .block ds ss => !ds.contains x && ss.any m
    | .fn f => fnM f
    | .call c args _ => m c || args.any (m ·.value)
    | .selfCall args _ => args.any (m ·.value)
    | .brk v => v.any m
    | .tryCatch b cs fin =>
      m b || cs.any (fun c => c.name != some x && m c.handler) || fin.any m
    | .classE c =>
      -- A class's own name is a label: its members reach the class through the variable. Its
      -- members are reached through `this`, and its parameters bind their names in its body.
      c.parents.contains x || c.params.any (fun p => p.default.any m) ||
        (!c.params.any (·.name == x) &&
          ((c.members ++ c.statics).any (fun mb => mb.value.any m) || c.init.any m))
    | .superCall q _ args _ => q == some x || args.any (m ·.value)

/-- The declarations of a block's statements that can be bound where they run rather than
hoisted: declared once, with a value, and mentioned neither by that value nor by an earlier
statement (a closure among them could read the cell before its definition writes it). With
`selfOk`, a class's mentions of its own name do not count: its definition binds that name. -/
def localDecls (stmts : List CE) (selfOk : Bool := false) : List String :=
  let fuel := 100000
  stmts.zipIdx.filterMap fun (s, i) =>
    match s with
    | .decl _ name _ (some v) =>
      let once := (stmts.filter fun t => match t with
        | .decl _ y _ _ => y == name
        | _ => false).length == 1
      let self := selfOk && match v with
        | .classE c => c.name == name
        | _ => false
      if name != "_" && once && (self || !mentions name fuel v) &&
          !(stmts.take i).any (mentions name fuel) then some name
      else none
    | _ => none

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

/-- `declared`, and for an immutable function its `sigEntry`. -/
def declaredSig (sc : Scope) (s : CE) (k : Kind) : Scope :=
  match s with
  | .decl false name _ (some (.fn _)) => (sigEntry name, .null) :: declared sc s k
  | _ => declared sc s k

/-- The value an early `return` left in `%rv`: the cell's, or its thunk's (`%rvbox`). -/
def rvGet (sc : Scope) : FE :=
  if (sc.lookup "%rvbox").isSome then .app (.deref (.var "%rv")) nullE else .deref (.var "%rv")

/-- Store the value of an early `return` in `%rv`. -/
def rvPut (sc : Scope) (v : FE) : FE :=
  .assign (.var "%rv") (if (sc.lookup "%rvbox").isSome then lamU v else v)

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

/-- The initial value of a slot of kind `k` until its definition runs. An instance has no
default value, so a slot that holds one starts with a placeholder: an instance of its class whose
members are all undefined, which no constructor runs on and nothing reads. -/
def slotDefault : Nat → Kind → TM FE
  | n + 1, .inst k => do
    let ks := ((← get).slotKinds[k]?.getD #[]).toList
    let fs ← ks.mapM fun kd => do pure [← slotDefault n kd, (.bool false : FE)]
    pure (.new .mutShared (2 * k + 1)
      ((([.int 0, .bool false] : List FE) ++ fs.flatten).foldr .cons .nil))
  | _, k => pure k.default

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

/-! ### Statically laid-out objects

When every class of a program is a class or a record without interfaces or static members, and
the translation knows the class of every receiver, an instance is an object of a class of the
program's class table: its identity, whether its constructor runs, then a value and a
definedness flag for each member slot. A class is its constructor. A member access resolves at
translation time and makes Babble Core's run-time checks in place, which the checker can type.
Otherwise the translation restarts with dispatchers (`dynMsg`). -/

def sId : Nat := 0
def sInit : Nat := 1
def sVal (i : Nat) : Nat := 2 + 2 * i
def sDef (i : Nat) : Nat := 3 + 2 * i

/-- The field of the `j`-th maker in the object of the `i`-th class, an interface: after a
placeholder and its static slots. -/
def makerField (i j : Nat) : TM Nat := do
  pure (1 + 2 * (((← get).classes[i]?.map (·.staticLayout.length)).getD 0) + j)

/-- What the static translation knows of the interfaces of the `k`-th class. -/
def objS (k : Nat) : TM ObjS := do pure (((← get).objInfo[k]?).getD {})

/-- Record what the static translation knows of the interfaces of the `k`-th class. -/
def setObjS (k : Nat) (info : ObjS) : TM Unit :=
  modify fun s =>
    let a := s.objInfo ++ Array.replicate (k + 1 - s.objInfo.size) {}
    { s with objInfo := a.set! k info }

/-- Whether the `k`-th class is the `i`-th or implements it, through the interfaces it
implements and those they extend. -/
def implements : Nat → Nat → Nat → TM Bool
  | 0, _, _ => pure false
  | n + 1, k, i => do
    if k == i then return true
    for p in (← objS k).parents do
      if ← implements n p i then return true
    pure false

/-- `findDefault`: the interface that provides the default method `name` of interface `t`: `t`
itself when it declares `name` with a value, none when it declares it without one, and
otherwise the first of its parents that provides one. -/
def findDefaultS : Nat → Nat → String → TM (Option Nat)
  | 0, _, _ => pure none
  | n + 1, t, name => do
    let info ← objS t
    if info.own.contains name then
      return if info.defaults.contains name then some t else none
    for p in info.parents do
      if let some d ← findDefaultS n p name then return some d
    pure none

/-- `collectDefaults`: every default method interface `t` provides, with the interface that
provides it, its own members hiding inherited ones. -/
def collectDefaultsS : Nat → Nat → TM (List (String × Nat))
  | 0, _ => pure []
  | n + 1, t => do
    let info ← objS t
    let putAbsent (acc more : List (String × Nat)) :=
      acc ++ more.filter fun (nm, _) => !acc.any (·.1 == nm)
    let mut inherited : List (String × Nat) := []
    for p in info.parents do
      inherited := putAbsent inherited (← collectDefaultsS n p)
    let own := info.defaults.map (·, t)
    pure (putAbsent (inherited.filter fun (nm, _) => !info.own.contains nm) own)

/-- The slot of member `name` of the `k`-th class, with its index and kind. The slots of the
default methods an instance inherits follow its own. -/
def slotOf (k : Nat) (name : String) (cls : Bool := false) :
    TM (Option (Core.MemberInfo × Nat × Kind)) := do
  let st ← get
  let some m := st.classes[k]? | dyn "unknown class"
  let (layout, kinds) := if cls then (m.staticLayout, st.staticKinds[k]?.getD #[])
    else (m.layout, st.slotKinds[k]?.getD #[])
  let info ← objS k
  let inh : List Core.MemberInfo := if cls then [] else info.inherited.map fun (nm, _) =>
    { name := nm, mutable := false, priv := false, ty := none, isMethod := true }
  pure (((layout ++ inh).zipIdx.find? (·.1.name == name)).map fun (mi, i) =>
    (mi, i, kinds[i]?.getD .unknown))

/-- The fields of slot `i` of an instance, or of a class object (`cls`), which holds its
constructor and then its static slots. -/
def fVal (cls : Bool) (i : Nat) : Nat := if cls then 1 + 2 * i else sVal i
def fDef (cls : Bool) (i : Nat) : Nat := if cls then 2 + 2 * i else sDef i

/-- Read member `name` of the instance of the `k`-th class `recv` evaluates to, or of the class
itself (`cls`), as its getter dispatcher does. -/
def staticGet (k : Nat) (recv : FE) (name : String) (own : Bool) (cls : Bool := false) :
    TM (FE × Kind) := do
  let r ← fresh "r"
  match ← slotOf k name cls with
  | none => pure (.letE r recv (.throw (.exn (← msgCode s!"No such member: {name}"))), .unknown)
  | some (mi, i, ki) =>
    let read : FE := .ite (.get (.var r) (fDef cls i)) (.get (.var r) (fVal cls i))
      (← raise s!"Member used before definition: {name}")
    let entry ← if mi.priv && !own then do
        -- A run-time error, ascribed the member's type for the checker.
        let e ← raise s!"{name} is private"
        pure (match ki.toTy? with
          | some t => asc t e
          | none => e)
      else pure read
    pure (.letE r recv entry, ki)

/-- Write `v` to member `name` of the instance of the `k`-th class the variable `r` holds, or of
the class itself (`cls`), as its setter dispatcher does: `v` is evaluated first, then the checks
run. Only an instance's own members are writable while its constructor runs. -/
def staticSet (k : Nat) (r : String) (name : String) (own : Bool) (v : FE) (vk : Kind)
    (cls : Bool := false) : TM FE := do
  -- A run-time error, ascribed the value's type for the checker.
  let fail (msg : String) : TM FE := do
    let e ← raise msg
    pure (match vk.toTy? with
      | some t => asc t e
      | none => e)
  let some m := (← get).classes[k]? | dyn "unknown class"
  let x ← fresh "v"
  let rv : FE := .var r
  let body ← match ← slotOf k name cls with
    | none => pure (.throw (.exn (← msgCode s!"No such member: {name}")))
    | some (mi, i, _) => do
      let write : FE := seqE (.set rv (fDef cls i) (.bool true))
        (.set rv (fVal cls i) (widen mi.ty (.var x, .unknown)).1)
      let checked ← if !cls && m.kind == .record then fail s!"Value members are read-only: {name}"
        else if !mi.mutable then fail s!"Cannot assign to def member: {name}"
        else do
          pure (.ite (.get rv (fDef cls i)) write
            (← raise s!"Member used before definition: {name}"))
      let main : FE := if own && !cls then .ite (.get rv sInit) write checked else checked
      let entry ← if mi.isMethod then fail s!"Cannot assign method: {name}" else pure main
      if mi.priv && !own then fail s!"{name} is private" else pure entry
  pure (.letE x v body)

/-- A view of interface `i` of `e`, a value of kind `k`: an instance of a class that implements
it, or a view of an interface that extends it. Its getters read the instance's members when
called, with its getter dispatcher's checks. -/
def viewOf : Nat → Kind → Nat → FE → TM FE
  | 0, _, _, _ => throw "too deep"
  | n + 1, k, i, e => do
    let info ← objS i
    let y ← fresh "w"
    let mut fs : Array FE := #[]
    match k with
    | .inst c =>
      unless ← implements 50 c i do dyn "an instance of a class outside the interface"
      fs := fs.push (.get (.var y) sId)
      for (name, kd) in info.members do
        let (g, kg) ← staticGet c (.var y) name false
        let g ← if kg == kd then pure g
          else match kd with
            | .view i' => viewOf n kg i' g
            | _ =>
              if kd.hasView || kg.hasView then dyn "a member of another kind than its interface's"
              else pure g
        fs := fs.push (lamU g)
    | .view j =>
      unless ← implements 50 j i do dyn "a view of an interface outside the interface"
      let jm := (← objS j).members
      fs := fs.push (.get (.var y) 0)
      for (name, kd) in info.members do
        match jm.zipIdx.find? (·.1.1 == name) with
        | some ((_, kj), idx) =>
          if kj != kd then dyn "a member of another kind than its interface's"
          fs := fs.push (.get (.var y) (1 + idx))
        | none => dyn "a member missing from a view"
    | _ => dyn "a value of unknown class where an interface is expected"
    pure (.letE y e (.new .mutShared (2 * i + 1) (fs.toList.foldr .cons .nil)))

/-- Convert `x` to kind `target`: a view of an interface, from an instance or another view. Other
kinds are unchanged, but a function that takes or returns a view cannot be converted. -/
def coerce (target : Kind) (x : FE × Kind) : TM (FE × Kind) := do
  match target with
  | .view i => if x.2 == .view i then pure x else pure (← viewOf 20 x.2 i x.1, .view i)
  | _ =>
    if target != x.2 && target != .unknown && (target.hasView || x.2.hasView) then
      dyn "a function whose kind involves an interface"
    pure x

/-- `String.valueOf` of the instance of the `k`-th class the variable `x` holds, as Babble Core's
`showV` renders it: its `toString()`, or a record's name and public fields. Babble Core is stuck
on a record field that is not defined yet; the translation throws there. -/
def staticShow : Nat → Nat → FE → TM FE
  | 0, _, _ => throw "too deep"
  | n + 1, k, x => do
    let st ← get
    let some m := st.classes[k]? | dyn "unknown class"
    let kinds := st.slotKinds[k]?.getD #[]
    let str (s : String) : FE := .lit (.str s)
    let shown (e : FE) (ke : Kind) : TM FE := do
      match ke with
      | .string => pure e
      | .int | .long | .double | .bool => pure (.bin .add (str "") e)
      | .inst k' => do
        let y ← fresh "s"
        pure (.letE y e (← staticShow n k' (.var y)))
      | _ => dyn "printing a value of unknown kind"
    if m.layout.any (fun mi => mi.name == "toString" && mi.isMethod) then
      let (meth, km) ← staticGet k x "toString" false
      let .fn [] r := km | dyn "a toString with parameters"
      return ← shown (.app meth nullE) r
    -- An enum's constant prints its name.
    if m.kind == .enum then return .get x (sVal 0)
    if m.kind != .record || m.name.isEmpty then dyn "printing an instance"
    let mut parts : List FE := []
    for (mi, i) in m.layout.zipIdx do
      if mi.isMethod || mi.priv then continue
      let v ← shown (.get x (sVal i)) (kinds[i]?.getD .unknown)
      let field : FE := .bin .add (str (mi.name ++ ": ")) v
      parts := parts ++ [.ite (.get x (sDef i)) field (.throw (.exn (-1)))]
    let inner := match parts with
      | [] => str ""
      | p :: ps => ps.foldl (fun acc q => .bin .add (.bin .add acc (str ", ")) q) p
    pure (.bin .add (.bin .add (str (m.name ++ "(")) inner) (str ")"))

/-- `Operators.equal` of instances `x` of the `ka`-th class and `y` of the `kb`-th: a record
equals an instance of the same class whose slots are structurally equal, other instances only
themselves. -/
def staticEq (ka kb : Nat) (x y : FE) : TM FE := do
  if ka != kb then return .bool false
  let st ← get
  let some m := st.classes[ka]? | dyn "unknown class"
  if m.kind != .record then return .bin .eq (.get x sId) (.get y sId)
  let kinds := st.slotKinds[ka]?.getD #[]
  let mut same : FE := .bool true
  for (mi, i) in m.layout.zipIdx.reverse do
    if mi.isMethod then continue
    let u : FE := .get x (sVal i)
    let v : FE := .get y (sVal i)
    let cmp ← match kinds[i]?.getD .unknown with
      | .int | .long | .double | .string | .bool | .num => pure (totalEq u v)
      | .inst k' =>
        if (st.classes[k']?.map (·.kind == .record)).getD true then
          dyn "record equality on a record field"
        else pure (.bin .eq (.get u sId) (.get v sId))
      | _ => dyn "record equality on a field of unknown kind"
    let da : FE := .get x (sDef i)
    let db : FE := .get y (sDef i)
    same := .ite (.ite da (.ite db cmp (.bool false)) (notE db)) same (.bool false)
  pure same

/-- The interfaces a class or an enum implements, by class index, and the default methods its
instances inherit from them, with the interface that provides each and its kind: the members
named `own` hide them. -/
def inheritedOf (outer : Scope) (parentNames own : List String) :
    TM (List Nat × List (String × Nat) × Array Kind) := do
  let mut parents : List Nat := []
  for p in parentNames do
    match outer.lookup p with
    | some (.iface j) => parents := parents ++ [j]
    | _ => dyn "a class implementing an unknown interface"
  let mut inherited : List (String × Nat) := []
  for p in parents do
    let more ← collectDefaultsS 50 p
    inherited := inherited ++ more.filter fun (nm, _) => !inherited.any (·.1 == nm)
  inherited := inherited.filter fun (nm, _) => !own.contains nm
  let mut kinds : Array Kind := #[]
  for (nm, t) in inherited do
    kinds := kinds.push (((← objS t).members.lookup nm).getD .unknown)
  pure (parents, inherited, kinds)

/-- Fill the slots of the default methods an instance `o` of the `k`-th class inherits, which
follow its `base` own slots: each is its interface's maker applied to a view of the instance. -/
def inheritedInit (scope : Scope) (k : Nat) (o : String) (base : Nat)
    (inherited : List (String × Nat)) : TM FE := do
  let mut steps : List FE := []
  for ((nm, t), j) in inherited.zipIdx do
    let some pm := (← get).classes[t]? | dyn "unknown class"
    if scope.lookup pm.name != some (.iface t) then dyn "an interface out of scope"
    let some idx := (← objS t).defaults.idxOf? nm | dyn "an inherited default"
    let view ← viewOf 20 (.inst k) t (.var o)
    let mf ← makerField t idx
    steps := steps ++ [seqE
      (.set (.var o) (sVal (base + j)) (.app (.get (.deref (.var pm.name)) mf) view))
      (.set (.var o) (sDef (base + j)) (.bool true))]
  pure (steps.foldr seqE nullE)

/-- The value of a literal, or of a negated numeric literal, if it is one Babble Core evaluates
without error. -/
def litValue? : CE → Option Core.Value
  | .lit .null => some .null
  | .lit (.bool b) => some (.bool b)
  | .lit (.int i) => if Core.InRange .i32 i then some (.int i) else none
  | .lit (.long i) => if Core.InRange .i64 i then some (.long i) else none
  | .lit (.double f) => some (.double f)
  | .lit (.str s) => some (.str s)
  | .unary .neg (.lit (.int i)) => if Core.InRange .i32 (-i) then some (.int (-i)) else none
  | .unary .neg (.lit (.long i)) => if Core.InRange .i64 (-i) then some (.long (-i)) else none
  | .unary .neg (.lit (.double f)) => some (.double (-f))
  | _ => none

/-- `structEqV` on literal values: integers by value whatever their width, other numbers as
`Double.equals` compares them, other values by equality. -/
def litEq : Core.Value → Core.Value → Bool
  | .int x, .int y | .int x, .long y | .long x, .int y | .long x, .long y => x == y
  | .double x, .double y => x.toBits == y.toBits || (x.isNaN && y.isNaN)
  | .double x, .int y | .double x, .long y => x.toBits == (Float.ofInt y).toBits
  | .int x, .double y | .long x, .double y => (Float.ofInt x).toBits == y.toBits
  | .bool x, .bool y => x == y
  | .str x, .str y => x == y
  | .null, .null => true
  | _, _ => false

/-- The kind and the term of a literal value. -/
def litTerm : Core.Value → Option (FE × Kind)
  | .null => some (nullE, .null)
  | .bool b => some (.bool b, .bool)
  | .int i => some (.int i, .int)
  | .long i => some (.lit (.long i), .long)
  | .double f => some (.lit (.double f), .double)
  | .str s => some (.lit (.str s), .string)
  | _ => none

/-- Whether `x`, of kind `kx`, equals literal value `v` as `structEqV` decides. -/
def litMatch (v : Core.Value) (x : FE) (kx : Kind) : TM FE := do
  let some (lv, kv) := litTerm v | dyn "an enum value that is not a literal"
  let integral (k : Kind) := k == .int || k == .long
  let numeric (k : Kind) := integral k || k == .double
  match kx with
  | .null => pure (.bool (kv == .null))
  | .int | .long | .double | .string | .bool =>
    if kv == .null then pure (.bool false)
    else if integral kx && integral kv then pure (.bin .eq x lv)
    else if numeric kx && numeric kv then pure (totalEq x lv)
    else if kx == kv then pure (.bin .eq x lv)
    else pure (.bool false)
  | _ => dyn "an enum's fromValue of a value of unknown kind"

/-- `a == b`, or `a != b` with `neg`, where one operand is `null`. The kind of the other does
not tell that it is not `null`, as the kind of `int?` is `int`'s. -/
def nullTest (neg : Bool) (a b : FE × Kind) : TM FE := do
  match a.2, b.2 with
  | .dead, _ | _, .dead => dyn "a dead class as an operand"
  | .null, .null => pure (seqE a.1 (seqE b.1 (.bool !neg)))
  | .null, _ | _, .null =>
    -- A term of kind `null` may be a loop or a call: its value is dropped.
    let side (x : FE × Kind) : FE := if x.2 == .null then seqE x.1 nullE else x.1
    pure (.bin (if neg then .ne else .eq) (side a) (side b))
  | _, _ => throw "comparison without null"

/-- `a op b` on translated operands, evaluated left to right: Featherweight's operators are Babble
Core's on scalars, and instances call their operator methods. -/
def binop (op : Core.BinOp) (a : FE × Kind) (b : FE × Kind) : TM (FE × Kind) := do
  if (op == .eq || op == .ne) && (a.2 == .null || b.2 == .null) then
    return (← nullTest (op == .ne) a b, .bool)
  if let .klass .. := a.2 then dyn "a class as an operand"
  if let .klass .. := b.2 then dyn "a class as an operand"
  if let .view i := a.2 then
    if let some m := op.method? then
      -- An operator method of an interface: its view's getter reads it.
      if let some ((_, km), idx) := (← objS i).members.zipIdx.find? (·.1.1 == m) then
        let x ← fresh "a"
        let y ← fresh "b"
        let (pk, kr) := match km with
          | .fn [p] r => (some p, r)
          | _ => (none, .unknown)
        let arg ← match pk with
          | some k' => coerce k' (widenTo pk (.var y, b.2))
          | none => pure (.var y, b.2)
        return (.letE x a.1 (.letE y b.1
          (.app (.app (.get (.var x) (1 + idx)) nullE) arg.1)), kr)
  match a.2, b.2 with
  | .view _, _ | _, .view _ | .iface _, _ | _, .iface _ => dyn "an interface value as an operand"
  | _, _ => pure ()
  if a.2 == .obj then
    -- An arithmetic or bitwise operator on an instance calls its operator method.
    if let some m := op.method? then
      let x ← fresh "a"
      let y ← fresh "b"
      return (.letE x a.1 (.letE y b.1 (.app (← getMember (.var x) m false) (.var y))), .unknown)
  if let .inst k := a.2 then
    if let some m := op.method? then
      let x ← fresh "a"
      let y ← fresh "b"
      let (meth, km) ← staticGet k (.var x) m false
      let (pk, kr) := match km with
        | .fn [p] r => (some p, r)
        | _ => (none, .unknown)
      let arg ← match pk with
        | some k' => coerce k' (widenTo pk (.var y, b.2))
        | none => pure (.var y, b.2)
      return (.letE x a.1 (.letE y b.1 (.app meth arg.1)), kr)
  let isObj := a.2.isObj || b.2.isObj
  match op with
  | .eq | .ne =>
    if isObj then
      let neg (e : FE) : FE := if op == .ne then notE e else e
      match a.2, b.2 with
      | ka, kb =>
        if ka.isNum || kb.isNum || ka == .bool || kb == .bool then
          -- An instance never equals a scalar.
          return (seqE a.1 (seqE b.1 (neg (.bool false))), .bool)
        let x ← fresh "a"
        let y ← fresh "b"
        if let (.inst ka', .inst kb') := (ka, kb) then
          return (.letE x a.1 (.letE y b.1 (neg (← staticEq ka' kb' (.var x) (.var y)))), .bool)
        if (← get).staticObj then dyn "equality with an instance of unknown class"
        return (.letE x a.1 (.letE y b.1 (neg (apps (.get (.var x) fEq) [.var x, .var y]))),
          .bool)
  | .lt | .le | .gt | .ge =>
    if let (.inst ka, .inst kb) := (a.2, b.2) then
      -- Constants of the same enum are ordered by ordinal (`BIP056-D6`).
      if ka == kb && ((← get).classes[ka]?.map (·.kind == .enum)).getD false then
        let x ← fresh "a"
        let y ← fresh "b"
        return (.letE x a.1 (.letE y b.1
          (.bin op (.get (.var x) (sVal 1)) (.get (.var y) (sVal 1)))), .bool)
    if (← get).staticObj && isObj then dyn "ordering of instances"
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
  if op == .add && a.2 == .string then
    if let .inst kb := b.2 then
      let x ← fresh "a"
      let y ← fresh "b"
      return (.letE x a.1 (.letE y b.1 (.bin .add (.var x) (← staticShow 50 kb (.var y)))),
        .string)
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
      -- A statically laid-out class is only constructed.
      | some (.ctor ..) => dyn "a class as a value"
      | some .dead => dyn "an interface, or a class whose slots have no types"
      | some k => do escape x; pure (.deref (.var x), k)
      | none => throw s!"the name {x} as a value"
    | .recurse =>
      if (sc.lookup "recurse").isSome then pure (.deref (.var "recurse"), .unknown)
      else throw "recurse outside a function"
    | .decl m name ty value => do
      -- A class's own methods construct it by the name its definition initializes.
      let sc' ← match value with
        | some (.classE c) =>
          if c.name != name then pure sc else do
          let k := (← get).classes.size
          if (← get).staticObj then
            if c.kind == .iface then pure ((name, Kind.iface k) :: sc) else
            if c.kind == .enum then pure ((name, Kind.klass k []) :: sc) else
            let ps := c.params.map fun p => kindOfTy sc p.ty
            pure ((name, if c.statics.isEmpty then Kind.ctor k ps else Kind.klass k ps) :: sc)
          else pure ((name, Kind.cls k) :: sc)
        | some (.fn f) => do
          if m then pure sc else
          addSig (.fn name) f.params
          pure (if (sc.lookup name).isSome then (sigEntry name, .null) :: sc else sc)
        | _ => pure sc
      let (v, k) ← match value with
        | some ve => do pure (widen ty (← trAt n sc' false (kindOfTy sc ty) ve))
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
        -- A variable of unknown kind, assigned before its declaration says it holds a view,
        -- cannot take an instance of a class that implements interfaces.
        if let (.unknown, .inst c) := (k0, k) then
          if !(← objS c).parents.isEmpty then
            dyn "an instance of a class with interfaces assigned to a variable of unknown kind"
        let (v, k) ← coerce k0 (widen ty (v, k))
        pure (.assign (.var name) v, k)
      | some o =>
        let (r, k') := widen ty (← binop o (.deref (.var name), k0) (v, k))
        pure (.assign (.var name) r, k')
    | .unary op a => do
      let (a', k) ← tr n sc false a
      match op, k with
      | .neg, .obj => pure (.app (← getMember a' "neg" false) nullE, .unknown)
      | .bitNot, .obj => pure (.app (← getMember a' "bitNot" false) nullE, .unknown)
      | .neg, .inst kc | .bitNot, .inst kc => do
        let (meth, km) ← staticGet kc a' (if op == .neg then "neg" else "bitNot") false
        pure (.app meth nullE, match km with
          | .fn _ r => r
          | _ => .unknown)
      | _, _ =>
      -- `-a` is `a * -1` and `~a` is `a ^ -1`, in `a`'s kind.
      let k' := if k.isNum then k else .num
      match op with
      | .neg => pure (.bin .mul a' (.int (-1)), k')
      | .bitNot => pure (.bin .bitXor a' (.int (-1)), k')
      | .not => pure (notE (← truth k a'), .bool)
    | .binary op a b => do
      if (op == .eq || op == .ne) && (← get).staticObj then
        let la ← trLookup n sc a
        let x ← if la.isSome then pure (nullE, Kind.unknown) else tr n sc false a
        let lb ← trLookup n sc b
        let y ← if lb.isSome then pure (nullE, Kind.unknown) else tr n sc false b
        if la.isSome || lb.isSome then
          let neg (e : FE) : FE := if op == .ne then notE e else e
          let u ← fresh "a"
          let w ← fresh "b"
          let none1 : FE := .bin .eq (.var u) (.int (-1))
          let none2 : FE := .bin .eq (.var w) (.int (-1))
          -- The ordinal a lookup found, or `-1`, against the other side.
          let other (k : Nat) (e : FE × Kind) (o : FE) : TM FE := match e.2 with
            | .inst k' => pure (if k == k' then .bin .eq o (.get (.var w) (sVal 1))
                else .bool false)
            | .null => pure (.bin .eq o (.int (-1)))
            | _ => dyn "a lookup against a value of unknown kind"
          let body ← match la, lb with
            | some (sa, ka), some (sb, kb) => pure (.letE u sa (.letE w sb
                (if ka == kb then .bin .eq (.var u) (.var w)
                  else .ite none1 none2 (.bool false))))
            | some (sa, ka), none => do
              pure (.letE u sa (.letE w y.1 (← other ka y (.var u))))
            | none, some (sb, kb) => do
              -- `w` holds the instance, `u` the ordinal, whatever side each came from.
              pure (.letE w x.1 (.letE u sb (← other kb x (.var u))))
            | none, none => pure nullE
          return (neg body, .bool)
        return ← binop op x y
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
      let lc := localDecls stmts (← get).staticObj
      let (b, k, sc'') ← trStmts n sc' tail false lc stmts
      pure (hoist sc'' (decls.filter (!lc.contains ·)) b, k)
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
        pure (seqE (rvPut sc v') (seqE (.assign (.var "%rf") (.bool true))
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
    | .nullCoalesce a b => do
      let (a', ka) ← tr n sc false a
      let (b', kb) ← tr n sc false b
      if ka == .null then return (seqE a' b', kb)
      if let .inst c := kb then
        if !(← objS c).parents.isEmpty then dyn "an instance where a view may be expected"
      let x ← fresh "x"
      pure (.letE x a' (.ite (.bin .eq (.var x) nullE) b' (.var x)), merge ka kb)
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
    | .classE c => do
      let c := nameMethods c
      if (← get).staticObj then
        -- An interface whose definition has no effect is dead until something uses it.
        let inert := c.kind == .iface && c.statics.isEmpty && c.members.all fun m =>
          match m.value with
          | none | some (.fn _) => true
          | _ => false
        let st ← get
        if c.kind == .iface then
          -- An interface the static translation cannot lay out is dead if it has no effect.
          return ← match (trIfaceS n sc c).run st with
            | .ok (r, st') => do set st'; pure r
            | .error why => if inert && why != chainMsg then pure (nullE, .dead) else throw why
        -- A class outside the fragment whose definition has no effect is dead too: when classes
        -- whose slots have no types are, even one that needs dispatchers.
        let dead := c.statics.isEmpty && (c.kind == .cls || c.kind == .record)
        return ← match (trClassS n sc c).run st with
          | .ok (r, st') => do set st'; pure r
          | .error why =>
            if dead && why != chainMsg && (!why.startsWith dynMsg || st.deadUntyped) then
              pure (nullE, .dead)
            else throw why
      orElse (trClass n sc c) fun why => do
        -- Defining a class with no static member, no instance and no default member value
        -- other than a function has no effect: it is opaque until it is used.
        let inert := c.statics.isEmpty && c.kind != .enum &&
          (c.kind != .iface || c.members.all fun m => match m.value with
            | none | some (.fn _) => true
            | _ => false)
        if inert then pure (← opaqueV why, .unknown) else throw why
    | .member o name safe => do
      if safe then throw "safe navigation"
      let (o', ko) ← tr n sc false o
      modify fun s => { s with lastMeth := none }
      escape ("." ++ name)
      if (← get).staticObj then
        match ko with
        | .inst kc =>
          let some m := (← get).classes[kc]? | dyn "unknown class"
          if m.kind == .enum && (← slotOf kc name).isNone then
            -- An enum constant's `toString` and `compareTo`, unless it defines them.
            let r ← fresh "r"
            if name == "toString" then
              return (.letE r o' (lamU (← staticShow 50 kc (.var r))), .fn [] .string)
            if name == "compareTo" then
              let t ← fresh "t"
              return (.letE r o' (.lam t (Kind.inst kc).annot
                (.bin .sub (.get (.var r) (sVal 1)) (.get (.var t) (sVal 1)))),
                .fn [.inst kc] .int)
          let r ← staticGet kc o' name o.isThis
          modify fun s => { s with lastMeth := some (.meth kc name) }
          return r
        | .klass kc _ =>
          let some m := (← get).classes[kc]? | dyn "unknown class"
          if m.kind == .enum && (name == "values" || name == "valueOf" ||
              (name == "fromValue" && m.layout.length > 2 && m.layout[2]?.map (·.name) ==
                some "value")) then
            dyn "an enum's values, valueOf or fromValue outside a comparison"
          return ← staticGet kc o' name o.isThis true
        | .iface kc => return ← staticGet kc o' name o.isThis true
        | .view i =>
          -- A view's getter reads the member from the instance it views.
          match (← objS i).members.zipIdx.find? (·.1.1 == name) with
          | some ((_, kd), idx) => return (.app (.get o' (1 + idx)) nullE, kd)
          | none => dyn "a member outside the interface"
        | _ => dyn "a member of a receiver of unknown class"
      -- An enum's constant is an instance.
      let k ← match ko with
        | .cls kc => do
          let some m := (← get).classes[kc]? | pure Kind.unknown
          pure (if m.constants.contains name && !m.statics.contains name then .obj else .unknown)
        | _ => pure .unknown
      pure (← getMember o' name o.isThis, k)
    | .setMember o name op value => do
      -- The receiver is evaluated first, and for `op=` the member is read before the value.
      let (o', ko) ← tr n sc false o
      let r ← fresh "r"
      let own := o.isThis
      let (v', k) ← tr n sc false value
      if (← get).staticObj then
        let (kc, cls) ← match ko with
          | .inst kc => pure (kc, false)
          | .klass kc _ | .iface kc => pure (kc, true)
          | _ => dyn "a member of a receiver of unknown class"
        match op with
        | none =>
          let target := ((← slotOf kc name cls).map (·.2.2)).getD .unknown
          let (v', k) ← coerce target (v', k)
          return (.letE r o' (← staticSet kc r name own v' k cls), k)
        | some bop =>
          let cur ← fresh "cur"
          let (curE, kcur) ← staticGet kc (.var r) name own cls
          let (nv, k') ← binop bop (.var cur, kcur) (v', k)
          return (.letE r o' (.letE cur curE (← staticSet kc r name own nv k' cls)), k')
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
      if (← get).staticObj then
        -- Its maker, in the object of the interface that provides it, applied to a view of
        -- `this`.
        let owner ← match sc.lookup "$class" with
          | some (.cls k) | some (.iface k) => pure k
          | _ => throw "super outside a class"
        let some thisK := sc.lookup "this" | throw "super outside a class"
        let target ← match qual with
          | some q => match sc.lookup q with
            | some (.iface t) => pure t
            | _ => dyn "super of an unknown interface"
          | none => do
            let cands ← (← objS owner).parents.filterM fun p => do
              pure (← findDefaultS 50 p name).isSome
            match cands with
            | [t] => pure t
            | _ => dyn "an ambiguous or missing super"
        let some prov ← findDefaultS 50 target name | dyn "super without a default"
        let pinfo ← objS prov
        let some idx := pinfo.defaults.idxOf? name | dyn "super without a default"
        let some pm := (← get).classes[prov]? | dyn "unknown class"
        if sc.lookup pm.name != some (.iface prov) then dyn "an interface out of scope"
        let view ← viewOf 20 thisK prov (.deref (.var "this"))
        let kd := (pinfo.members.lookup name).getD .unknown
        return ← trArgs n sc (.app (.get (.deref (.var pm.name)) (← makerField prov idx)) view)
          kd args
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
    -- A `break` or `continue` here is this loop's, never an enclosing one's.
    let sc := ("%lrd", if keep then Kind.null else .bool) :: sc.filter (·.1 != "%bk")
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
      let lc := localDecls stmts (← get).staticObj
      let (b, _, sc'') ← trStmts n sc' false true lc stmts
      pure (hoist sc'' (decls.filter (!lc.contains ·)) b, .null)
    | .while .. => trLoop n sc false e
    | .forIn _ (.range ..) _ => trLoop n sc false e
    | _ => tr n sc false e

/-- A block's statements: their values in sequence, the last one's being the block's. A
declaration's kind is recorded for the statements after it. -/
def trStmts : Nat → Scope → Bool → Bool → List String → List CE → TM (FE × Kind × Scope)
  | 0, _, _, _, _, _ => throw "too deep"
  | _ + 1, sc, _, _, _, [] => pure (nullE, .null, sc)
  | n + 1, sc, tail, discard, lc, s :: rest => do
    let last := rest.isEmpty
    let (s', k) ← if last && !discard then tr n sc tail s else trD n sc s
    let sc' := declaredSig sc s k
    -- A declaration in `lc` binds its cell where it runs (`localDecls`).
    if let .decl _ name _ _ := s then
      if lc.contains name then
        let .assign (.var x) v := s' | throw "a declaration that cannot be bound in place"
        if x != name then throw "a declaration that cannot be bound in place"
        let (r, kr, sc'') ← if last then pure ((.deref (.var x) : FE), k, sc')
          else trStmts n sc' tail discard lc rest
        return (.letE x (.ref v) r, kr, sc'')
    if last then return (s', k, sc')
    let (r, kr, sc'') ← trStmts n sc' tail discard lc rest
    pure (seqE s' r, kr, sc'')

/-- The statements of a function body with early returns: each statement that returns early
runs under a handler, and the function returns `%rv` after it if `%rf` is set. A declaration in
`lc` that does not return early binds its cell where it runs; the result lists them. -/
def trStmtsRet : Nat → Scope → List String → List CE →
    TM (FE × Kind × Scope × List String)
  | 0, _, _, _ => throw "too deep"
  | _ + 1, sc, _, [] => pure (nullE, .null, sc, [])
  | n + 1, sc, lc, s :: rest => do
    let last := rest.isEmpty
    -- A statement before the last is discarded.
    let trS (sc : Scope) : TM (FE × Kind) := if last then tr n sc true s else trD n sc s
    let (s', k, jumps) ← orElse (do let (s', k) ← trS sc; pure (s', k, false))
      fun why => do
        if why != "return outside tail position" then throw why
        let (s', k) ← trS (("%ret", .unknown) :: sc)
        pure (s', k, true)
    let sc' := declaredSig sc s k
    let here : Option (String × FE) := match s, s' with
      | .decl _ name _ _, .assign (.var x) v =>
        if !jumps && lc.contains name && x == name then some (name, v) else none
      | _, _ => none
    let (r, kr, sc'', bound) ← if last then pure (s', k, sc', [])
      else trStmtsRet n sc' lc rest
    if let some (x, v) := here then
      return if last then (.letE x (.ref v) (.deref (.var x)), k, sc', [x])
        else (.letE x (.ref v) r, kr, sc'', x :: bound)
    if !jumps then
      return (if last then (s', k, sc', bound) else (seqE s' r, kr, sc'', bound))
    let v ← fresh "v"
    let x ← fresh "x"
    -- The value of a statement left by a `return`, which is never used: the last statement's
    -- is the result's type.
    let left : FE := if last then rvGet sc else k.default
    let caught : FE := .tryE s' x (.ite (.deref (.var "%rf")) left (.throw (.var x)))
    let after : FE := if last then .var v else r
    pure (.letE v caught (.ite (.deref (.var "%rf")) (rvGet sc) after), .unknown, sc'', bound)

/-- A function literal: curried parameters, each a cell, and `recurse` a cell holding the
function. -/
def trFn : Nat → Scope → Core.FnDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, f => do
    addDefaulted f.name f.params
    let outerParams := (← get).selfParams
    modify fun s => { s with selfParams := some f.params }
    -- A type parameter may shadow a class: a generic function's types say nothing of kinds.
    let kindOfTy (sc : Scope) := kindOfTy (if f.generic then [] else sc)
    let pks := f.params.map fun p => kindOfTy sc p.ty
    -- The kind of `recurse` needs the declared result.
    let declared : Kind := match f.ret with
      | some _ => .fn pks (kindOfTy sc f.ret)
      | none => .unknown
    -- A function body is not inside the loops and functions around it.
    let outer := sc.filter fun (x, _) =>
      x != "%ret" && x != "%bk" && x != "%lrd" && x != "%rvbox"
    -- `%rv` holds a thunk of the result when the result's kind has no well-typed default.
    let rk : Kind := match f.ret with
      | some _ => kindOfTy sc f.ret
      | none => .null
    let box := !rk.hasDefault
    let sc' := (f.params.zip pks).reverse.map (fun (p, k) => (p.name, k)) ++
      f.params.map (fun p => (tyKey p.name, tyKind p.ty)) ++ ("recurse", declared) ::
      (if box then [("%rvbox", Kind.bool)] else []) ++ outer
    let retDefault : FE := if box then (Kind.fn [] rk).default else rk.default
    let target : Kind := match f.ret with
      | some _ => kindOfTy sc f.ret
      | none => .unknown
    let (body, kb) ← orElse (trAt n sc' true target f.body) fun why => do
      if why != "return outside tail position" then throw why
      -- An early `return` sets `%rf`, stores its value in `%rv`, and throws to the end of the
      -- statement of the body that contains it: the statements after it, and a self tail call
      -- among them, stay outside any handler.
      let b ← match f.body with
        | .block ds ss => do
          let (b, _, sc'', bound) ←
            trStmtsRet n (ds.map (·, Kind.unknown) ++ declTypes ss ++ sc')
              (localDecls ss (← get).staticObj) ss
          pure (hoist sc'' (ds.filter (!bound.contains ·)) b)
        | e => do
          let (b, _) ← tr n (("%ret", .unknown) :: sc') true e
          let x ← fresh "x"
          pure (.tryE b x (.ite (.deref (.var "%rf")) (rvGet sc') (.throw (.var x))))
      pure (.letE "%rf" (.ref (.bool false)) (.letE "%rv" (.ref retDefault) b), Kind.unknown)
    modify fun s => { s with selfParams := outerParams }
    let self ← fresh "self"
    let (body, kr) ← coerce target (widen f.ret (body, kb))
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
    let builtin := match callee with
      | .var x => if (sc.lookup x).isSome then none else Core.Builtin.ofName? x
      | _ => none
    if builtin.isSome && args.any (·.name.isSome) then throw "named arguments of a built-in"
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
      modify fun s => { s with lastMeth := none }
      let (f, kf) ← match callee with
        | .var x => match sc.lookup x with
          | some (.ctor k ps) => pure ((.deref (.var x) : FE), Kind.ctor k ps)
          | _ => tr n sc false callee
        | _ => tr n sc false callee
      -- A statically laid-out class is its constructor, or holds it.
      let f : FE := match kf with
        | .klass .. => .get f 0
        | _ => f
      let ctorOf : Option Nat := match kf with
        | .ctor k _ | .klass k _ | .cls k => some k
        | _ => none
      let kf : Kind := match kf with
        | .ctor k ps | .klass k ps => .fn ps (.inst k)
        | k => k
      -- Calling a class runs its constructor.
      let fn : FE := match kf with
        | .cls _ => .get f fCtor
        | _ => f
      let sig ← match callee, kf with
        | .var x, .fn .. | .var x, .unknown =>
          -- The name means the function literal unless a nearer entry shadows it.
          match sc.find? fun (y, _) => y == x || y == sigEntry x with
          | some (y, _) => if y == x then pure none else sigOf (.fn x)
          | none => pure none
        | .recurse, _ => pure (← get).selfParams
        | .member .., .fn .. | .member .., .unknown => do
          match (← get).lastMeth with
          | some key => sigOf key
          | none => pure none
        | _, _ => pure none
      let sig ← match ctorOf with
        | some k => sigOf (.ctor k)
        | none => pure sig
      -- The callee is called, not used as a value.
      let name := match callee with
        | .var x => some x
        | .member _ m _ => some ("." ++ m)
        | _ => none
      if name.isSome && (← get).escaped.head? == name then
        modify fun s => { s with escaped := s.escaped.tail }
      let (call, k) ← trCallArgs n sc fn kf name sig args
      pure (call, match kf with
        | .cls _ => .obj
        | _ => k)

/-- Translate `e` where a value of kind `target` is expected, converting it (`coerce`): in each
branch of a conditional when `target` is a view, as the branches may hold instances of different
classes. -/
def trAt : Nat → Scope → Bool → Kind → CE → TM (FE × Kind)
  | 0, _, _, _, _ => throw "too deep"
  | n + 1, sc, tail, target, e => do
    match target, e with
    | .view _, .ite c t (some el) =>
      let (c', kc) ← tr n sc false c
      let (t', _) ← trAt n sc tail target t
      let (e', _) ← trAt n sc tail target el
      pure (.ite (← truth kc c') t' e', target)
    | .view _, .block [] [x] => trAt n sc tail target x
    | _, _ => coerce target (← tr n sc tail e)

/-- Apply `f`, of kind `kf`, to `args`, where `sig` gives its parameters if they are known and `name`
the name it is called by. When
arguments are named or missing, they are evaluated in the call's order, as Babble Core does, then
each default value in turn, which may mention the parameters before it and nothing else: another
variable it names would be the function's, not the caller's. -/
def trCallArgs : Nat → Scope → FE → Kind → Option String → Option (List Core.Param) → List Core.Arg →
    TM (FE × Kind)
  | 0, _, _, _, _, _, _ => throw "too deep"
  | n + 1, sc, f, kf, name, sig, args => do
    let some params := sig | do
      if args.any (·.name.isSome) then throw "named arguments of an unknown function"
      modify fun s => { s with blindCalls := (name, args.length) :: s.blindCalls }
      trArgs n sc f kf args
    if args.length == params.length && args.all (·.name.isNone) then
      return ← trArgs n sc f kf args
    let (pks, kr) : List (Option Kind) × Kind := match kf with
      | .fn ps r => if ps.length == params.length then (ps.map some, r)
        else (params.map fun _ => none, .unknown)
      | _ => (params.map fun _ => none, .unknown)
    let conv (pk : Option Kind) (sc : Scope) (e : CE) : TM (FE × Kind) := do
      match pk with
      | some k => pure (widenTo pk (← trAt n sc false k e))
      | none => do
        let a ← tr n sc false e
        if let .inst c := a.2 then
          if !(← objS c).parents.isEmpty then
            dyn "an instance of a class with interfaces passed to a function of unknown kind"
        pure a
    let fv ← fresh "f"
    let mut binds : Array (FE → FE) := #[.letE fv f]
    -- The arguments, by the index of their parameter.
    let mut given : List (Nat × String) := []
    let mut pos := 0
    for a in args do
      let i ← match a.name with
        | none => pure pos
        | some nm => match params.findIdx? (·.name == nm) with
          | some i => pure i
          | none => throw "an argument without a parameter"
      if a.name.isNone then pos := pos + 1
      if i ≥ params.length || (given.lookup i).isSome then
        throw "an argument without a parameter"
      let t ← fresh "a"
      binds := binds.push (.letE t (← conv (pks[i]?.join) sc a.value).1)
      given := given ++ [(i, t)]
    let usesCells := params.any (·.default.isSome)
    let mut dsc : Scope := []
    let mut vals : Array String := #[]
    for (p, i) in params.zipIdx do
      let t ← match given.lookup i with
        | some t => pure t
        | none => do
          let some d := p.default | throw "a missing argument"
          let t ← fresh "d"
          let dsc' := dsc
          let (d', _) ← orElse (conv (pks[i]?.join) dsc' d) fun _ =>
            throw "default arguments that name other variables"
          binds := binds.push (.letE t d')
          pure t
      vals := vals.push t
      if usesCells then
        binds := binds.push (.letE p.name (.ref (widen p.ty (.var t, .unknown)).1))
        dsc := (p.name, (pks[i]?.join).getD .unknown) :: (tyKey p.name, tyKind p.ty) :: dsc
    let call := vals.foldl (fun acc t => .app acc (.var t)) (.var fv : FE)
    pure (binds.foldr (fun b acc => b acc) call, kr)

/-- Apply `f`, a function of kind `kf`, to `args` one at a time. A function of known kind takes
its arguments widened and converted to its parameters' kinds, and returns its result's. One of
unknown kind cannot take an instance of a class that implements interfaces, which it might
expect as a view. -/
def trArgs : Nat → Scope → FE → Kind → List Core.Arg → TM (FE × Kind)
  | 0, _, _, _, _ => throw "too deep"
  | n + 1, sc, f, kf, args => do
    let pks := match kf with
      | .fn ps _ => if ps.length == args.length then ps.map some else args.map fun _ => none
      | _ => args.map fun _ => none
    let mut call := f
    for (a, pk) in args.zip pks do
      let a' ← match pk with
        | some k => do pure (widenTo pk (← trAt n sc false k a.value))
        | none => do
          let a' ← tr n sc false a.value
          if let .inst c := a'.2 then
            if !(← objS c).parents.isEmpty then
              dyn "an instance of a class with interfaces passed to a function of unknown kind"
          pure a'
      call := .app call a'.1
    if args.isEmpty then call := .app call nullE
    pure (call, match kf with
      | .fn ps r => if ps.length == args.length then r else .unknown
      | _ => .unknown)

/-- An interface, laid out statically (see *Statically laid-out objects*): an object of class
`2i+2` holding a maker of each of its own default methods. A maker takes a view of the receiver,
binds `this` to it and returns the method, as Babble Core's default bound to its receiver; it is
created where the interface is defined, so the method sees that scope. A value of the interface
is a view, an object of class `2i+1` (`viewOf`). -/
def trIfaceS : Nat → Scope → Core.ClassDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, c => do
    let outer := sc.filter fun (x, _) =>
      x != "%ret" && x != "%bk" && x != "%lrd" && x != "%rvbox"
    let mut parents : List Nat := []
    for p in c.parents do
      match outer.lookup p with
      | some (.iface j) => parents := parents ++ [j]
      | _ => dyn "an interface extending an unknown interface"
    addDefaultedMembers c.members
    let i := (← get).classes.size
    let ownK (m : Core.Member) : Kind := match m.ty, m.value with
      | some _, _ => kindOfTy outer m.ty
      | none, some (.fn f) =>
        if f.ret.isSome && !f.generic then
          .fn (f.params.map fun p => kindOfTy outer p.ty) (kindOfTy outer f.ret)
        else .unknown
      | _, _ => .unknown
    let mut members : List (String × Kind) := c.members.map fun m => (m.name, ownK m)
    for j in parents do
      for (nm, kd) in (← objS j).members do
        match members.lookup nm with
        | some kd' =>
          if kd' != kd then dyn "an interface member of another kind than its parent's"
        | none => members := members ++ [(nm, kd)]
    let defaults := (c.members.filter (·.value.isSome)).map (·.name)
    let staticLayout : List Core.MemberInfo := c.statics.map fun m =>
      { name := m.name, mutable := m.mutable, priv := m.priv, ty := m.ty, isMethod := m.isMethod }
    let staticK (m : Core.Member) : Kind := match m.ty, m.value with
      | some _, _ => kindOfTy outer m.ty
      | none, some (.fn f) =>
        if f.ret.isSome && !f.generic then
          .fn (f.params.map fun p => kindOfTy outer p.ty) (kindOfTy outer f.ret)
        else .unknown
      | none, some (.lit (.bool _)) => .bool
      | none, some (.lit (.int _)) => .int
      | none, some (.lit (.long _)) => .long
      | none, some (.lit (.double _)) => .double
      | none, some (.lit (.str _)) => .string
      | _, _ => .unknown
    modify fun s => { s with
      classes := s.classes.push
        { name := c.name, kind := c.kind, layout := c.layout, staticLayout }
      slotKinds := s.slotKinds.push #[]
      staticKinds := s.staticKinds.push (c.statics.map staticK).toArray }
    setObjS i { parents, members, own := c.members.map (·.name), defaults }
    -- Its views' class table entry: the identity, then a getter of each member.
    let gtys := members.filterMap fun (_, kd) => (Kind.fn [] kd).toTy?
    if gtys.length == members.length then
      modify fun s => { s with
        table := s.table.push (2 * i + 1, ⟨.int, false⟩ :: gtys.map (⟨·, false⟩)) }
    let mscope : Scope := ("this", .view i) :: ("$class", .iface i) :: outer
    let self := outer.lookup c.name == some (.iface i)
    let mut makers : Array FE := #[]
    let mut mdefaults : Array FE := #[]
    let mut mtys : Array (Option Ty) := #[]
    for m in c.members do
      match m.value with
      | some (.fn f) =>
        if !self && mentions c.name 100000 (.fn f) then
          dyn "a default method that names its interface"
        let (body, kf) ← tr n mscope false (.fn f)
        let t ← fresh "t"
        makers := makers.push (.lam t (Kind.view i).annot (.letE "this" (.ref (.var t)) body))
        mdefaults := mdefaults.push (Kind.fn [.view i] kf).default
        mtys := mtys.push (Kind.fn [.view i] kf).toTy?
      | some _ => dyn "an interface member whose value is not a function"
      | none => pure ()
    -- Its static members, defined in order with `this` the interface, as a class's.
    let cv ← fresh "C"
    let sscope : Scope := ("this", .iface i) :: ("$class", .iface i) :: outer
    let mut statics : Array FE := #[]
    for (m, j) in c.statics.zipIdx do
      match m.value with
      | some e =>
        let (v, kv) ← coerce (kindOfTy outer m.ty) (widen m.ty (← tr n sscope false e))
        let cur := ((← get).staticKinds[i]?.bind (·[j]?)).getD .unknown
        if cur == .unknown && !(m.mutable && kv == .null) then
          modify fun s => { s with staticKinds := s.staticKinds.modify i (·.set! j kv) }
        statics := statics.push
          (seqE (.set (.var cv) (fVal true j) v) (.set (.var cv) (fDef true j) (.bool true)))
      | none => pure ()
    let skinds := ((← get).staticKinds[i]?.getD #[]).toList
    let sslots : List FE :=
      (← skinds.mapM fun kd => do pure [← slotDefault 3 kd, (.bool false : FE)]).flatten
    let stys := skinds.filterMap Kind.toTy?
    let tys := mtys.toList.filterMap id
    if tys.length == mtys.size && stys.length == skinds.length then
      modify fun s => { s with table := s.table.push (2 * i + 2, ⟨.int, false⟩ ::
        (stys.map fun t => [(⟨t, true⟩ : Field), ⟨.bool, true⟩]).flatten ++
        tys.map (⟨·, true⟩)) }
    -- An interface whose members do not all have types has no effect until it is used: it is
    -- dead, as such a class is.
    if (← get).deadUntyped && c.statics.isEmpty &&
        (gtys.length != members.length || tys.length != mtys.size) then
      return (nullE, .dead)
    -- The makers are written once the interface's name is bound, as they may read it.
    let newI : FE := .new .mutShared (2 * i + 2)
      (((.int 0 : FE) :: sslots ++ mdefaults.toList).foldr .cons .nil)
    let base := 1 + 2 * c.statics.length
    let setMakers : List FE := makers.toList.zipIdx.map fun (mk, j) =>
      .set (.var cv) (base + j) mk
    let body : FE := .letE "this" (.ref (.var cv)) (statics.foldr seqE (.var cv))
    let body : FE := setMakers.foldr seqE body
    pure (.letE cv newI (if self then .letE c.name (.ref (.var cv)) body else body), .iface i)

/-- `E.fromValue(v)` or `E.valueOf(s)` on an enum `E` laid out statically, as the ordinal of the
constant it finds, or `-1` for none, with the enum's index. Babble Core's `fromValue` finds the
constant whose value `structEqV` equals `v`, and `valueOf` the constant of that name. `none` for
any other expression. -/
def trLookup : Nat → Scope → CE → TM (Option (FE × Nat))
  | 0, _, _ => throw "too deep"
  | n + 1, sc, e => do
    let .call (.member (.var r) nm false) [⟨none, arg⟩] _ := e | return none
    let some (.klass k _) := sc.lookup r | return none
    let some m := (← get).classes[k]? | return none
    if m.kind != .enum then return none
    let info ← objS k
    let (a', ka) ← tr n sc false arg
    let x ← fresh "v"
    let mut acc : FE := .int (-1)
    if nm == "fromValue" && !info.values.isEmpty then
      for (v, j) in info.values.zipIdx.reverse do
        acc := .ite (← litMatch v (.var x) ka) (.int j) acc
    else if nm == "valueOf" then
      if ka != .string then dyn "an enum's valueOf of a value that is not a string"
      for (nm', j) in info.byName.reverse do
        acc := .ite (.bin .eq (.var x) (.lit (.str nm'))) (.int j) acc
    else return none
    let rv ← fresh "r"
    pure (some (.letE rv (.deref (.var r)) (.letE x a' acc), k))

/-- An enum, laid out statically (see *Statically laid-out objects*). Its constants are
instances of class `2k+1` whose slots hold its name, ordinal, value, methods and inherited
default methods, all defined from the start; its methods are translated once, as makers that
bind `this` to a constant, as Babble Core binds the methods it evaluates once. The enum is an
object of class `2k+2` holding its statics and then a slot of each constant's name, aliases
included, so `E.NAME` reads a static slot. Babble Core defines the constants in order, then the
statics, which see the constants by name. A valued enum's values must be literals: a duplicate
value throws where Babble Core throws, and `fromValue` compares them (`trLookup`). -/
def trEnumS : Nat → Scope → Core.ClassDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, c => do
    let outer := sc.filter fun (x, _) =>
      x != "%ret" && x != "%bk" && x != "%lrd" && x != "%rvbox"
    let k := (← get).classes.size
    let layout := c.layout
    let (parents, inherited, inhKinds) ← inheritedOf outer c.parents (layout.map (·.name))
    let consts := c.members.filter (!·.isMethod)
    let methods := c.members.filter (·.isMethod)
    -- A constant naming an earlier one is an alias of it; the others are new, in ordinal order.
    let mut byName : List (String × Nat) := []
    let mut values : List Core.Value := []
    let mut count := 0
    let mut dup : Option String := none
    for m in consts do
      let target := match m.value with
        | some (.var t) => byName.lookup t
        | _ => none
      match target with
      | some j => byName := byName ++ [(m.name, j)]
      | none =>
        if c.valued then
          let some e := m.value | dyn "an enum constant without a value"
          let some v := litValue? e | dyn "an enum value that is not a literal"
          if dup.isNone && values.any (litEq · v) then
            dup := some s!"Duplicate enum value: {v.format}"
          values := values ++ [v]
        byName := byName ++ [(m.name, count)]
        count := count + 1
    let methodK (m : Core.Member) : Kind := match m.ty, m.value with
      | some _, _ => kindOfTy outer m.ty
      | none, some (.fn f) =>
        if f.ret.isSome && !f.generic then
          .fn (f.params.map fun p => kindOfTy outer p.ty) (kindOfTy outer f.ret)
        else .unknown
      | _, _ => .unknown
    let vk : Kind := match (values.filterMap litTerm).map (·.2) with
      | [] => .unknown
      | k0 :: ks => if ks.all (· == k0) then k0 else .unknown
    let vbase := if c.valued then 3 else 2
    let own : List Kind :=
      [.string, .int] ++ (if c.valued then [vk] else []) ++ methods.map methodK
    let staticK (m : Core.Member) : Kind := match m.ty, m.value with
      | some _, _ => kindOfTy outer m.ty
      | none, some (.lit (.bool _)) => .bool
      | none, some (.lit (.int _)) => .int
      | none, some (.lit (.long _)) => .long
      | none, some (.lit (.double _)) => .double
      | none, some (.lit (.str _)) => .string
      | none, some v@(.fn _) => methodK { m with value := some v }
      | _, _ => .unknown
    let staticLayout : List Core.MemberInfo :=
      (c.statics.map fun m =>
        { name := m.name, mutable := m.mutable, priv := m.priv, ty := m.ty,
          isMethod := m.isMethod }) ++
      byName.map fun (nm, _) =>
        { name := nm, mutable := false, priv := false, ty := none, isMethod := false }
    modify fun s => { s with
      classes := s.classes.push { name := c.name, kind := c.kind, layout, staticLayout }
      slotKinds := s.slotKinds.push (own.toArray ++ inhKinds)
      staticKinds := s.staticKinds.push
        ((c.statics.map staticK).toArray ++ (byName.map fun _ => Kind.inst k).toArray) }
    setObjS k { parents, inherited, byName, values }
    -- The methods, as makers taking the constant that is `this`. They do not see the constants
    -- by name.
    let mscope : Scope := ("this", .inst k) :: ("$class", .cls k) :: outer
    let mut makers : List (String × FE) := []
    let mut msets : List (Nat × String) := []
    for (m, j) in methods.zipIdx do
      let some e := m.value | continue
      if byName.any (fun (nm, _) => mentions nm 100000 e) then
        dyn "an enum method that names a constant"
      let (body, kf) ← tr n mscope false e
      let mk ← fresh "mk"
      let t ← fresh "t"
      makers := makers ++ [(mk, .lam t (Kind.inst k).annot (.letE "this" (.ref (.var t)) body))]
      let i := vbase + j
      let cur := ((← get).slotKinds[k]?.bind (·[i]?)).getD .unknown
      if cur == .unknown then
        modify fun s => { s with slotKinds := s.slotKinds.modify k (·.set! i kf) }
      msets := msets ++ [(i, mk)]
    let kinds := ((← get).slotKinds[k]?.getD #[]).toList
    -- The constants, each bound to its name for the statics, and stored in the enum's slots.
    let cv ← fresh "C"
    let ns := c.statics.length
    let mut steps : List (FE → FE) := []
    let mut made : Array String := #[]
    for ((nm, j), idx) in byName.zipIdx do
      if j == made.size then
        let o ← fresh "e"
        let id ← fresh "id"
        let valueSlot : List FE := match values[j]?.bind litTerm with
          | some (v, _) => [v, .bool true]
          | none => []
        let rest : List FE := (kinds.drop vbase).map fun kd => kd.default
        let slots : List FE := [.lit (.str nm), .bool true, .int j, .bool true] ++
          valueSlot ++ (rest.map fun d => [d, (.bool true : FE)]).flatten
        let newE : FE := .new .mutShared (2 * k + 1)
          ((([.var id, .bool false] : List FE) ++ slots).foldr .cons .nil)
        let sets : List FE := msets.map fun (i, mk) =>
          .set (.var o) (sVal i) (.app (.var mk) (.var o))
        let inh ← if inherited.isEmpty then pure nullE
          else inheritedInit outer k o layout.length inherited
        let ctorE : FE := withId id (.letE o newE (seqE (sets.foldr seqE inh) (.var o)))
        let ov ← fresh "k"
        steps := steps ++ [((fun acc => .letE ov ctorE acc) : FE → FE)]
        made := made.push ov
      let some ov := made[j]? | dyn "an enum constant"
      let si := ns + idx
      let step : FE → FE := fun acc => .letE nm (.ref (.var ov)) (seqE (seqE
        (.set (.var cv) (fVal true si) (.var ov)) (.set (.var cv) (fDef true si) (.bool true)))
        acc)
      steps := steps ++ [step]
    -- The statics, in order, with `this` the enum and the constants in scope by name.
    let sscope : Scope := byName.map (fun (nm, _) => (nm, Kind.inst k)) ++
      (("this", .klass k []) :: ("$class", .cls k) :: outer)
    let mut statics : List FE := []
    for (m, j) in c.statics.zipIdx do
      match m.value with
      | some e =>
        let (v, kv) ← coerce (kindOfTy outer m.ty) (widen m.ty (← tr n sscope false e))
        let cur := ((← get).staticKinds[k]?.bind (·[j]?)).getD .unknown
        if cur == .unknown && !(m.mutable && kv == .null) then
          modify fun s => { s with staticKinds := s.staticKinds.modify k (·.set! j kv) }
        statics := statics ++
          [seqE (.set (.var cv) (fVal true j) v) (.set (.var cv) (fDef true j) (.bool true))]
      | none => pure ()
    -- Its class table entries, when every slot's kind has a type.
    let kinds := ((← get).slotKinds[k]?.getD #[]).toList
    let tys := kinds.filterMap Kind.toTy?
    if tys.length == kinds.length then
      modify fun s => { s with table := s.table.push (2 * k + 1, [⟨.int, false⟩, ⟨.bool, true⟩] ++
        (tys.map fun t => [(⟨t, true⟩ : Field), ⟨.bool, true⟩]).flatten) }
    let skinds := ((← get).staticKinds[k]?.getD #[]).toList
    let stys := skinds.filterMap Kind.toTy?
    if stys.length == skinds.length then
      modify fun s => { s with table := s.table.push (2 * k + 2, ⟨.int, false⟩ ::
        (stys.map fun t => [(⟨t, true⟩ : Field), ⟨.bool, true⟩]).flatten) }
    if let some msg := dup then
      -- Ascribed the enum's type for the checker.
      let e ← raise msg
      return (match (Kind.klass k []).toTy? with
        | some t => asc t e
        | none => e, .klass k [])
    let sslots : List FE :=
      (← skinds.mapM fun kd => do pure [← slotDefault 3 kd, (.bool false : FE)]).flatten
    let newC : FE := .new .mutShared (2 * k + 2) (((.int 0 : FE) :: sslots).foldr .cons .nil)
    let tail : FE := .letE "this" (.ref (.var cv)) (statics.foldr seqE (.var cv))
    let body : FE := makers.foldr (fun (mk, f) acc => .letE mk f acc)
      (steps.foldr (fun st acc => st acc) tail)
    let self := outer.lookup c.name == some (.klass k [])
    pure (.letE cv newC (if self then .letE c.name (.ref (.var cv)) body else body), .klass k [])

/-- A class or a record, laid out statically (see *Statically laid-out objects*): its
constructor allocates the instance with its parameter members defined, binds its plain
parameters to cells, defines the other members in order and runs the `init` block, as
`trClass`'s does. Each slot's kind is its declaration's or, failing one, its value's. -/
def trClassS : Nat → Scope → Core.ClassDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, c => do
    match c.kind with
    | .iface => dyn "an interface"
    | .enum => return ← trEnumS n sc c
    | _ => pure ()
    -- A class body is not inside the loops and functions around it.
    let outer := sc.filter fun (x, _) => x != "%ret" && x != "%bk" && x != "%lrd"
    let k := (← get).classes.size
    addClassSigs k c
    let layout := c.layout
    let ps := c.params.map fun p => kindOfTy outer p.ty
    let declaredIn (ms : List Core.Member) (mi : Core.MemberInfo) : Kind :=
      match mi.ty with
      | some _ => kindOfTy outer mi.ty
      | none =>
        match (ms.find? (·.name == mi.name)).bind (·.value) with
        | some (.fn f) =>
          if f.ret.isSome && !f.generic then
            .fn (f.params.map fun p => kindOfTy outer p.ty) (kindOfTy outer f.ret)
          else .unknown
        | some (.lit (.bool _)) => .bool
        | some (.lit (.int _)) => .int
        | some (.lit (.long _)) => .long
        | some (.lit (.double _)) => .double
        | some (.lit (.str _)) => .string
        | _ => .unknown
    let staticLayout : List Core.MemberInfo := c.statics.map fun m =>
      { name := m.name, mutable := m.mutable, priv := m.priv, ty := m.ty, isMethod := m.isMethod }
    -- Its interfaces, and the default methods its instances inherit from them, whose slots
    -- follow its members'.
    let (parents, inherited, inhKinds) ← inheritedOf outer c.parents (layout.map (·.name))
    modify fun s => { s with
      classes := s.classes.push { name := c.name, kind := c.kind, layout, staticLayout }
      slotKinds := s.slotKinds.push ((layout.map (declaredIn c.members)).toArray ++ inhKinds)
      staticKinds := s.staticKinds.push (staticLayout.map (declaredIn c.statics)).toArray }
    setObjS k { parents, inherited }
    let mut scope : Scope := ("this", .inst k) :: ("$class", .cls k) :: outer
    let o ← fresh "o"
    let slot (name : String) : Option Nat := (layout.zipIdx.find? (·.1.name == name)).map (·.2)
    let mut binders : List String := []
    let mut initVals : List (Nat × FE) := []
    let mut steps : Array (FE → FE) := #[]
    for p in c.params do
      let a ← fresh "a"
      binders := binders ++ [a]
      let av := (widen p.ty (.var a, .unknown)).1
      if c.kind == .record || p.member.isSome then
        let some i := slot p.name | throw s!"no slot for {p.name}"
        initVals := initVals ++ [(i, av)]
      else if p.name != "_" then
        steps := steps.push (.letE p.name (.ref av))
        scope := (p.name, kindOfTy outer p.ty) :: (tyKey p.name, tyKind p.ty) :: scope
    for m in c.members do
      match m.value with
      | some e =>
        let some i := slot m.name | throw s!"no slot for {m.name}"
        let (v, kv) ← coerce (kindOfTy outer m.ty) (widen m.ty (← tr n scope false e))
        let cur := ((← get).slotKinds[k]?.bind (·[i]?)).getD .unknown
        if cur == .unknown && !(m.mutable && kv == .null) then
          modify fun s => { s with slotKinds := s.slotKinds.modify k (·.set! i kv) }
        steps := steps.push (seqE (seqE (.set (.var o) (sVal i) v)
          (.set (.var o) (sDef i) (.bool true))))
      | none => pure ()
    let initB ← match c.init with
      | some b => do let (b', _) ← trD n scope b; pure (seqE b' nullE)
      | none => pure nullE
    -- The inherited default methods come first: each is its interface's maker applied to a
    -- view of the instance.
    if !inherited.isEmpty then
      let inh ← inheritedInit scope k o layout.length inherited
      steps := #[fun acc => seqE inh acc] ++ steps
    let body := steps.foldr (fun st acc => st acc) initB
    let kinds := ((← get).slotKinds[k]?.getD #[]).toList
    let slotsE : List FE := (← (List.range kinds.length).zipIdx.mapM fun (_, i) =>
      match initVals.lookup i with
      | some v => pure [v, .bool true]
      | none => do pure [← slotDefault 3 (kinds[i]?.getD .unknown), .bool false]).flatten
    let id ← fresh "id"
    let x ← fresh "x"
    let done : FE := .set (.var o) sInit (.bool false)
    let newE : FE := .new .mutShared (2 * k + 1)
      ((([.var id, .bool true] : List FE) ++ slotsE).foldr .cons .nil)
    -- Inside its definition, a class's name is bound to it: to the class object of a class
    -- with static members, and to the constructor otherwise.
    let self := match outer.lookup c.name with
      | some (.ctor k' _) | some (.klass k' _) | some (.inst k') => k' == k
      | _ => false
    let selfLet (v : FE) (b : FE) : FE := if self then .letE c.name (.ref v) b else b
    let ctorBody : FE := withId id (.letE o newE (.letE "this" (.ref (.var o))
      (seqE (.tryE body x (seqE done (.throw (.var x)))) (seqE done (.var o)))))
    let ctorFn : FE := match binders with
      | [] => lamU ctorBody
      | _ => (binders.zip ps).foldr (fun (a, pk) acc => .lam a pk.annot acc) ctorBody
    -- Its class table entry, when every slot's kind has a type.
    let tys := kinds.filterMap Kind.toTy?
    if tys.length == kinds.length then
      let fs : List Field := [⟨.int, false⟩, ⟨.bool, true⟩] ++
        (tys.map fun t => [(⟨t, true⟩ : Field), ⟨.bool, true⟩]).flatten
      modify fun s => { s with table := s.table.push (2 * k + 1, fs) }
    -- A class whose slots do not all have types has no effect until it is used: it is dead.
    if tys.length != kinds.length && c.statics.isEmpty && (← get).deadUntyped then
      return (nullE, .dead)
    if c.statics.isEmpty then
      let dflt := (Kind.ctor k ps).default
      return (if self then .letE c.name (.ref dflt)
          (seqE (.assign (.var c.name) ctorFn) (.deref (.var c.name)))
        else ctorFn, .ctor k ps)
    -- The class object: its constructor and its static slots, defined in order with `this` the
    -- class.
    let cv ← fresh "C"
    let sscope : Scope := ("this", .klass k ps) :: ("$class", .cls k) :: outer
    let mut statics : Array FE := #[]
    for (m, i) in c.statics.zipIdx do
      match m.value with
      | some e =>
        let (v, kv) ← coerce (kindOfTy outer m.ty) (widen m.ty (← tr n sscope false e))
        let cur := ((← get).staticKinds[k]?.bind (·[i]?)).getD .unknown
        if cur == .unknown && !(m.mutable && kv == .null) then
          modify fun s => { s with staticKinds := s.staticKinds.modify k (·.set! i kv) }
        statics := statics.push
          (seqE (.set (.var cv) (fVal true i) v) (.set (.var cv) (fDef true i) (.bool true)))
      | none => pure ()
    let skinds := ((← get).staticKinds[k]?.getD #[]).toList
    let sslots : List FE :=
      (← skinds.mapM fun kd => do pure [← slotDefault 3 kd, (.bool false : FE)]).flatten
    let newC : FE :=
      .new .mutShared (2 * k + 2) (((Kind.ctor k ps).default :: sslots).foldr .cons .nil)
    let stys := skinds.filterMap Kind.toTy?
    if let some ct := (Kind.ctor k ps).toTy? then
      if stys.length == skinds.length then
        let fs : List Field := ⟨ct, true⟩ ::
          (stys.map fun t => [(⟨t, true⟩ : Field), ⟨.bool, true⟩]).flatten
        modify fun s => { s with table := s.table.push (2 * k + 2, fs) }
    pure (.letE cv newC (selfLet (.var cv) (seqE (.set (.var cv) 0 ctorFn)
        (.letE "this" (.ref (.var cv)) (statics.foldr seqE (.var cv))))),
      .klass k ps)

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
    addClassSigs k c
    let inhNames : List String := if isIface then [] else classInh.map (·.1)
    let defNames : List String :=
      if isIface then ifaceInh.map (·.1) ++ ownDefaults.map (·.1) else []
    let parentInfo : List (String × Nat) := parents.map fun (pv, _, kp) => (pv, kp)
    let info : ClassMeta := ⟨c.name, c.kind, layout, inhNames, defNames, slotVal nStatic,
      parentInfo, constants, c.statics.map (·.name), []⟩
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
      (← eqDispatch false []) false ctor (.var cid)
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
    let result : FE := .var cv
    let kind : Kind := .cls k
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
      match k with
      | .view _ | .iface _ => dyn "printing an interface value"
      | _ => pure ()
      if let .inst kc := k then
        let y ← fresh "s"
        return #[.letE y e' (← staticShow 50 kc (.var y))]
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
  /-- The class table of its statically laid-out classes. -/
  table : Array (Nat × List Field) := #[]

def translate (prog : CE) (fuel : Nat := 100000) : Except String Program := do
  -- Statically laid-out objects and string output first, with classes whose slots do not all
  -- have types dead, then alive; then dispatchers, with string output unless a printed value is
  -- not a scalar.
  let run (st : TState) := (trD fuel [] prog).run st
  let ((e, _), st) ← match run { staticObj := true, deadUntyped := true } with
    | .ok r => pure r
    | .error _ =>
      match run { staticObj := true } with
      | .ok r => pure r
      | .error _ =>
        let first := run {}
        match first with
        | .error why => if why == chainMsg then run { strOut := false } else first
        | .ok r => pure r
  -- A function with default arguments that reaches a call as a value would be applied to too few.
  if st.underApplied then
    throw "default arguments of a function called as a value"
  let out : FE := if st.strOut then .lit (.str "") else nullE
  pure { term := .letE outVar (.ref out) (.letE oidVar (.ref (.int 0)) e),
         messages := st.messages, opaques := st.opaques,
         classes := st.classes, table := st.table }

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

/-- The class table of a translated program: its statically laid-out classes. -/
def Program.classTable (p : Program) : ClassTable := fun c => (p.table.find? (·.1 == c)).map (·.2)

/-- Whether the checker types the translated term, closed and outside any region. -/
def Program.typed (p : Program) : Bool := (tc p.classTable Ctx.empty p.term none).isSome

/-- A short rendering of a kind, for diagnostics. -/
def Kind.brief : Kind → String
  | .int => "int" | .bool => "bool" | .long => "long" | .double => "double"
  | .string => "string" | .null => "null" | .unknown => "?" | .num => "num" | .exn => "exn"
  | .fn ps r => "fn(" ++ ", ".intercalate (ps.attach.map fun ⟨p, _⟩ => p.brief) ++ "):" ++ r.brief
  | .cls k => s!"cls {k}" | .obj => "obj" | .inst k => s!"inst {k}"
  | .ctor k _ => s!"ctor {k}" | .klass k _ => s!"klass {k}" | .dead => "dead"
  | .view i => s!"view {i}" | .iface i => s!"iface {i}"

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
      | .new q c args, _ =>
        (args.toList.zip ((CT c).getD [])).map fun (a, f) => (Γ, a, some (q.adapt f.ty))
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
    match (trD 100000 [] prog).run { staticObj := true, deadUntyped := true } with
    | .error why =>
      -- A dead definition that is used: why it is dead.
      let why := if why != dynMsg ++ ": an interface, or a class whose slots have no types" then why
        else match (trD 100000 [] prog).run { staticObj := true } with
          | .error why' => if why'.startsWith dynMsg then why ++ " (" ++ why' ++ ")" else why
          | .ok _ => why
      if why.startsWith dynMsg then why else
      match translate prog with
      | .error why => why
      | .ok p => (blame p.classTable 10000 Ctx.empty p.term none).getD "typed"
    | .ok (_, st) =>
      -- The slots without a type of the classes outside the class table.
      let untyped := st.classes.toList.zipIdx.filterMap fun (m, k) =>
        if st.table.any (·.1 == 2 * k + 1) then none else
        let ks := (st.slotKinds[k]?.getD #[]).toList
        some (m.name ++ "(" ++ ", ".intercalate ((m.layout.zip ks).filterMap fun (mi, kd) =>
          if kd.toTy?.isSome then none else some (mi.name ++ ": " ++ kd.brief)) ++ ")")
      match translate prog with
      | .error why => why
      | .ok p => (blame p.classTable 10000 Ctx.empty p.term none).getD "typed" ++
        (if untyped.isEmpty then "" else " | untyped slots " ++ " ".intercalate untyped)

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
