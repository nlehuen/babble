/-
  BabbleFormal.Featherweight.FromCore
  From Babble Core to Featherweight Babble (`BIP046-P3`): a translation of the fragment the two
  share, and a differential run of both on the `.batest.md` specifications.

  The translation follows Babble Core's own model of variables: every variable is a cell, so a
  block allocates a cell for each name it declares (hoisting), a `def` or `var` writes it, and a
  closure shares the cells it captures. Multi-parameter functions are curried, and every function
  binds `recurse` to a cell holding itself. Loops become recursion through a cell (Landin's knot),
  `x mod y` becomes `x - (x // y) * y`, and comparisons and `and`/`or`/`not` become `<` and `if`.
  `null` is the exception value `-1`, which the fragment never throws. `return`, `break` and
  `continue` outside tail position record the jump in a cell and throw `null`, which the
  enclosing function or loop catches; user `catch` clauses and `finally` let it through.

  Output is a chain of objects in the heap: the cell at location 0 holds the latest piece
  printed, which links to the previous one. A piece is a value, rendered as `String.valueOf`
  renders it, or a string literal of the program, by index. `exception("m")` and a failing
  `assert` throw an exception value whose code indexes the message Babble Core reports; code 0
  is Featherweight's `// by zero`, Java's `ArithmeticException`.

  The translation is not proven: it is checked by running both interpreters on every
  `.batest.md` case that Babble Core passes and that the translation accepts, and comparing their
  standard output and uncaught exceptions. A class definition without static members, and a
  function literal outside the fragment, have no effect when evaluated: they become an opaque
  value, on which any operation is stuck, so a program that uses them is not judged. What the
  translation rejects is outside the shared fragment: strings other than printed literals,
  `long`, `double`, bitwise operators, class members, comparisons with `null`, typed `catch`
  clauses, named and default arguments.
-/
import BabbleFormal.Core.Run
import BabbleFormal.Featherweight.Exec

namespace BabbleFormal.Featherweight.FromCore

abbrev CE := BabbleFormal.Core.Expr
abbrev FE := BabbleFormal.Featherweight.Expr

/-- What the translation knows statically of a value. -/
inductive Kind where
  | int | bool | null | unknown
  deriving BEq, Inhabited

abbrev Scope := List (String × Kind)

structure TState where
  fresh : Nat := 0
  /-- The string literals the program prints. -/
  strings : Array String := #[]
  /-- The message Babble Core reports for each exception code. -/
  messages : Array String := #["java.lang.ArithmeticException: / by zero"]
  /-- Why each opaque value is outside the fragment. -/
  opaques : Array String := #[]

abbrev TM := StateT TState (Except String)

def fresh (base : String) : TM String := do
  let s ← get
  set { s with fresh := s.fresh + 1 }
  pure s!"%{base}{s.fresh}"

def strIdx (str : String) : TM Int := do
  let s ← get
  set { s with strings := s.strings.push str }
  pure s.strings.size

def msgCode (m : String) : TM Int := do
  let s ← get
  set { s with messages := s.messages.push m }
  pure s.messages.size

/-- `null`. -/
def nullE : FE := .exn (-1)

/-- A value outside the fragment whose creation has no effect (a class without a static block,
a function the translation rejects), with the reason: every use of it is stuck, and it cannot be
printed. -/
def opaqueV (why : String) : TM FE := do
  let s ← get
  set { s with opaques := s.opaques.push why }
  pure (.exn (-2 - s.opaques.size))

/-- Translate with `act`, or, if it fails, roll back and run `alt` with the reason. -/
def orElse (act : TM α) (alt : String → TM α) : TM α := do
  let st ← get
  match act.run st with
  | .ok (r, st') => set st'; pure r
  | .error why => alt why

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

/-- Print a piece: a value (`kind` 0) or a string literal (`kind` 1). -/
def emit (kind : Int) (payload : FE) : FE :=
  .assign (.var outVar)
    (.new .mutShared 0 (.cons (.int kind) (.cons payload (.cons (.deref (.var outVar)) .nil))))

def seqE (a b : FE) : FE := .letE "%_" a b

def notE (a : FE) : FE := .ite a (.bool false) (.bool true)

def lamE (x : String) (b : FE) : FE := .lam x .int b

/-- The truth value of a translated term, as `Truth.test` gives it. -/
def truth (k : Kind) (e : FE) : TM FE :=
  match k with
  | .int => pure (notE (.bin .eq e (.int 0)))
  | .bool | .unknown => pure e
  | .null => throw "a condition on null"

def merge : Kind → Kind → Kind
  | .int, .int => .int
  | .bool, .bool => .bool
  | _, _ => .unknown

def checkTy : Option Core.Ty → TM Unit
  | some .long => throw "long"
  | some .double => throw "double"
  | some .string => throw "strings"
  | _ => pure ()

def kindOfTy : Option Core.Ty → Kind
  | some .int => .int
  | some .bool => .bool
  | _ => .unknown

/-- `a op b` on translated operands, evaluated left to right. -/
def binop (op : Core.BinOp) (a : FE × Kind) (b : FE × Kind) : TM (FE × Kind) := do
  let two (f : FE → FE → FE) : TM FE := do
    let x ← fresh "a"
    let y ← fresh "b"
    pure (.letE x a.1 (.letE y b.1 (f (.var x) (.var y))))
  match op with
  | .add => pure (.bin .add a.1 b.1, .int)
  | .sub => pure (.bin .sub a.1 b.1, .int)
  | .mul => pure (.bin .mul a.1 b.1, .int)
  | .floorDiv => pure (.bin .floorDiv a.1 b.1, .int)
  | .mod => pure (← two fun x y => .bin .sub x (.bin .mul (.bin .floorDiv x y) y), .int)
  | .lt => pure (.bin .lt a.1 b.1, .bool)
  | .gt => pure (← two fun x y => .bin .lt y x, .bool)
  | .le => pure (← two fun x y => notE (.bin .lt y x), .bool)
  | .ge => pure (← two fun x y => notE (.bin .lt x y), .bool)
  | .eq | .ne =>
    let neg (e : FE) : FE := if op == .ne then notE e else e
    match a.2, b.2 with
    | .null, _ | _, .null => throw "comparison with null"
    | .bool, _ | _, .bool => pure (neg (← two fun x y => .ite x y (notE y)), .bool)
    | _, _ => pure (neg (.bin .eq a.1 b.1), .bool)
  | .div => throw "floating-point division"
  | _ => throw "bitwise and shift operators"

/-- Whether a term is a string: a literal, or a concatenation with one. -/
def isStr : Nat → CE → Bool
  | 0, _ => false
  | _ + 1, .lit (.str _) => true
  | n + 1, .binary .add a b => isStr n a || isStr n b
  | _, _ => false

/-- A piece of printed output: a string literal or a translated value. -/
inductive Piece where
  | lit (idx : Int)
  | val (e : FE)

/-- The cells of a loop: its result `%lr`, and `%bk` if a `break` or `continue` needs it. -/
def loopCells (mech : Bool) (body : FE) : FE :=
  .letE "%lr" (.ref nullE) (if mech then .letE "%bk" (.ref (.int 0)) body else body)

/-- One iteration: run the body into `%lr`, then `next`. With `%bk`, a `break` stops the loop
and a `continue` goes on to `next`. -/
def iterate (mech : Bool) (body next : FE) : TM FE := do
  if !mech then return seqE (.assign (.var "%lr") body) next
  let s ← fresh "s"
  let x ← fresh "x"
  let c ← fresh "c"
  let handler : FE := .letE c (.deref (.var "%bk")) (seqE (.assign (.var "%bk") (.int 0))
    (.ite (.bin .eq (.var c) (.int 0)) (.throw (.var x)) (.var c)))
  pure (.letE s (.tryE (seqE (.assign (.var "%lr") body) (.int 0)) x handler)
    (.ite (.bin .eq (.var s) (.int 1)) (.deref (.var "%lr")) next))

/-- Wrap `body` in the cells of the declarations `ds`. -/
def hoist (ds : List String) (body : FE) : FE :=
  ds.foldr (fun d acc => .letE d (.ref nullE) acc) body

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
      | .long _ => throw "long"
      | .double _ => throw "double"
      | .str _ => throw "strings"
    | .var x =>
      match sc.lookup x with
      | some k => pure (.deref (.var x), k)
      | none => throw s!"the name {x} as a value"
    | .recurse =>
      if (sc.lookup "recurse").isSome then pure (.deref (.var "recurse"), .unknown)
      else throw "recurse outside a function"
    | .decl _ name ty value => do
      checkTy ty
      let (v, k) ← match value with
        | some ve => tr n sc false ve
        | none => pure (nullE, .null)
      if name == "_" then pure (v, k)
      else if (sc.lookup name).isSome then pure (.assign (.var name) v, k)
      else throw s!"{name} is not declared"
    | .assign name op value => do
      let some k0 := sc.lookup name | throw s!"no variable {name}"
      let (v, k) ← tr n sc false value
      match op with
      | none => pure (.assign (.var name) v, k)
      | some o =>
        let (r, k') ← binop o (.deref (.var name), k0) (v, k)
        pure (.assign (.var name) r, k')
    | .unary op a => do
      let (a', k) ← tr n sc false a
      match op with
      | .neg => pure (.bin .sub (.int 0) a', .int)
      | .bitNot => pure (.bin .sub (.bin .sub (.int 0) a') (.int 1), .int)
      | .not => pure (notE (← truth k a'), .bool)
    | .binary op a b => do
      if op == .add && (isStr n a || isStr n b) then throw "strings"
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
    | .while c body => do
      let (c', kc) ← tr n sc false c
      let (mech, b') ← trLoopBody n sc body
      let w ← fresh "w"
      let again : FE := .app (.deref (.var w)) nullE
      let loop : FE := lamE "%u" (.ite (← truth kc c') (← iterate mech b' again)
        (.deref (.var "%lr")))
      pure (loopCells mech (.letE w (.ref nullE) (seqE (.assign (.var w) loop) again)), .unknown)
    | .forIn name (.range a b incl) body => do
      let (a', _) ← tr n sc false a
      let (b', _) ← tr n sc false b
      let (mech, body') ← trLoopBody n ((name, .int) :: sc) body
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
      let iter ← iterate mech (.letE name (.ref (.deref (.var i))) body') next
      let loop : FE := lamE "%u" (.ite more iter (.deref (.var "%lr")))
      pure (.letE lo a' (.letE hi b' (.letE i (.ref (.var lo))
        (loopCells mech (.letE w (.ref nullE) (seqE (.assign (.var w) loop) again))))), .unknown)
    | .block decls stmts => do
      let sc' := decls.map (·, Kind.unknown) ++ sc
      let (b, k) ← trStmts n sc' tail stmts
      pure (hoist decls b, k)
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
          let (h', kh) ← tr n ((x, .unknown) :: sc) tail c.handler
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
        -- An exception from `finally` replaces a value, but not a primary exception.
        let (f', _) ← tr n sc false fe
        let v ← fresh "v"
        let x ← fresh "x"
        let y ← fresh "y"
        -- A jump in flight runs `finally` without suppressing its exceptions.
        let primary : FE := seqE (.tryE f' y nullE) (.throw (.var x))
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
        pure (seqE (.assign (.var "%lr") v') (seqE (.assign (.var "%bk") (.int 1))
          (.throw nullE)), .unknown)
      else throw "break"
    | .cont =>
      if (sc.lookup "%bk").isSome then
        pure (seqE (.assign (.var "%bk") (.int 2)) (.throw nullE), .unknown)
      else throw "continue"
    | .classE c =>
      -- Defining a class without static members has no effect: it is opaque until it is used.
      if c.statics.isEmpty && c.kind != .enum then do pure (← opaqueV "classes", .unknown)
      else throw "classes"
    | .member .. => throw "members"
    | .setMember .. => throw "members"
    | .superCall .. => throw "members"

/-- A loop body, and whether it needs the `break`/`continue` cell `%bk`. -/
def trLoopBody : Nat → Scope → CE → TM (Bool × FE)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, body =>
    orElse (do let (b, _) ← tr n sc false body; pure (false, b)) fun why => do
      if why != "break" && why != "continue" then throw why
      let (b, _) ← tr n (("%bk", .unknown) :: sc) false body
      pure (true, b)

/-- A block's statements: their values in sequence, the last one's being the block's. A
declaration's kind is recorded for the statements after it. -/
def trStmts : Nat → Scope → Bool → List CE → TM (FE × Kind)
  | 0, _, _, _ => throw "too deep"
  | _ + 1, _, _, [] => pure (nullE, .null)
  | n + 1, sc, tail, [s] => tr n sc tail s
  | n + 1, sc, tail, s :: rest => do
    let (s', k) ← tr n sc false s
    let sc' := match s with
      | .decl m name ty _ =>
        let k' := match kindOfTy ty with
          | .unknown => if m && k == .null then .unknown else k
          | k' => k'
        (name, k') :: sc
      | _ => sc
    let (r, kr) ← trStmts n sc' tail rest
    pure (seqE s' r, kr)

/-- The statements of a function body with early returns: each statement that returns early
runs under a handler, and the function returns `%rv` after it if `%rf` is set. -/
def trStmtsRet : Nat → Scope → List CE → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | _ + 1, _, [] => pure (nullE, .null)
  | n + 1, sc, s :: rest => do
    let last := rest.isEmpty
    let (s', k, jumps) ← orElse (do let (s', k) ← tr n sc last s; pure (s', k, false))
      fun why => do
        if why != "return outside tail position" then throw why
        let (s', k) ← tr n (("%ret", .unknown) :: sc) last s
        pure (s', k, true)
    let sc' := match s with
      | .decl m name ty _ =>
        let k' := match kindOfTy ty with
          | .unknown => if m && k == .null then .unknown else k
          | k' => k'
        (name, k') :: sc
      | _ => sc
    let (r, kr) ← if last then pure (s', k) else trStmtsRet n sc' rest
    if !jumps then
      return (if last then (s', k) else (seqE s' r, kr))
    let v ← fresh "v"
    let x ← fresh "x"
    let caught : FE := .tryE s' x (.ite (.deref (.var "%rf")) nullE (.throw (.var x)))
    let after : FE := if last then .var v else r
    pure (.letE v caught (.ite (.deref (.var "%rf")) (.deref (.var "%rv")) after), .unknown)

/-- A function literal: curried parameters, each a cell, and `recurse` a cell holding the
function. -/
def trFn : Nat → Scope → Core.FnDef → TM (FE × Kind)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, f => do
    for p in f.params do
      checkTy p.ty
      if p.default.isSome then throw "default arguments"
    checkTy f.ret
    let ps := f.params.map (·.name)
    -- A function body is not inside the loops and functions around it.
    let outer := sc.filter fun (x, _) => x != "%ret" && x != "%bk"
    let sc' := f.params.reverse.map (fun p => (p.name, kindOfTy p.ty)) ++
      ("recurse", Kind.unknown) :: outer
    let body ← orElse (do let (b, _) ← tr n sc' true f.body; pure b) fun why => do
      if why != "return outside tail position" then throw why
      -- An early `return` sets `%rf`, stores its value in `%rv`, and throws to the end of the
      -- statement of the body that contains it: the statements after it, and a self tail call
      -- among them, stay outside any handler.
      let b ← match f.body with
        | .block ds ss => do
          let (b, _) ← trStmtsRet n (ds.map (·, Kind.unknown) ++ sc') ss
          pure (hoist ds b)
        | e => do
          let (b, _) ← tr n (("%ret", .unknown) :: sc') true e
          let x ← fresh "x"
          pure (.tryE b x (.ite (.deref (.var "%rf")) (.deref (.var "%rv")) (.throw (.var x))))
      pure (.letE "%rf" (.ref (.bool false)) (.letE "%rv" (.ref nullE) b))
    let self ← fresh "self"
    let body := .letE "recurse" (.var self)
      (ps.foldr (fun p acc => .letE p (.ref (.var p)) acc) body)
    let lam := match ps with
      | [] => lamE "%u" body
      | _ => ps.foldr (fun p acc => lamE p acc) body
    pure (.letE self (.ref nullE) (seqE (.assign (.var self) lam) (.deref (.var self))), .unknown)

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
      let mut pieces : Array Piece := #[]
      for a in args do
        pieces := pieces ++ (← trPieces n sc a.value)
      let mut temps : Array (String × FE) := #[]
      let mut emits : Array FE := #[]
      for p in pieces do
        match p with
        | .lit i => emits := emits.push (emit 1 (.int i))
        | .val e =>
          let t ← fresh "p"
          temps := temps.push (t, e)
          emits := emits.push (emit 0 (.var t))
      if builtin == some .println then emits := emits.push (emit 1 (.int (← strIdx "\n")))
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
      let (f, _) ← tr n sc false callee
      let mut call := f
      for a in args do
        let (a', _) ← tr n sc false a.value
        call := .app call a'
      if args.isEmpty then call := .app call nullE
      pure (call, .unknown)

/-- The pieces a printed argument prints: string literals and values, in order. -/
def trPieces : Nat → Scope → CE → TM (Array Piece)
  | 0, _, _ => throw "too deep"
  | n + 1, sc, e =>
    match e with
    | .lit (.str s) => do pure #[.lit (← strIdx s)]
    | .binary .add a b =>
      if isStr n a || isStr n b then do
        pure ((← trPieces n sc a) ++ (← trPieces n sc b))
      else do
        let (e', _) ← tr n sc false e
        pure #[.val e']
    | _ => do
      let (e', _) ← tr n sc false e
      pure #[.val e']

end

/-- A translated program, with the tables that decode its output and exceptions. -/
structure Program where
  term : FE
  strings : Array String
  messages : Array String
  opaques : Array String

def translate (prog : CE) (fuel : Nat := 100000) : Except String Program := do
  let ((e, _), st) ← (tr fuel [] false prog).run {}
  pure { term := .letE outVar (.ref nullE) e, strings := st.strings, messages := st.messages,
         opaques := st.opaques }

/-! ### Running the translation -/

/-- `String.valueOf` of a Featherweight value of the fragment. -/
def render : FE → Option String
  | .int i => some (toString i)
  | .bool b => some (if b then "true" else "false")
  | .exn c => if c = -1 then some "null" else none
  | _ => none

/-- The standard output a heap records: the pieces chained from location 0, oldest first. -/
def output (p : Program) (μ : AHeap) : Option String := Id.run do
  let some (HObj.cell v) := μ[0]? | return none
  let mut cur := v
  let mut pieces : List String := []
  for _ in [0:μ.size + 1] do
    match cur with
    | .loc l =>
      match μ[l]? with
      | some (.obj _ _ [.int k, payload, next]) =>
        let piece := if k = 0 then render payload
          else match payload with
            | .int i => p.strings[i.toNat]?
            | _ => none
        match piece with
        | some s => pieces := s :: pieces
        | none => return none
        cur := next
      | _ => return none
    | .exn c => if c = -1 then return some (String.join pieces) else return none
    | _ => return none
  return none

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
  | .bin .. => "an operator on non-integers"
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
  | agree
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
            if out == coreOut then .agree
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
            else .agree
          | _ => .disagree s!"Featherweight threw <{m}>, Babble Core succeeded"
  | _ => .skip "Babble Core does not finish"

end BabbleFormal.Featherweight.FromCore
