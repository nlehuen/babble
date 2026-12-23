/-
  BabbleFormal.Core.Eval
  The Babble Core evaluator: a big-step, fuel-indexed definitional interpreter that mirrors
  `org.babblelang.engine.impl.Interpreter` (`BIP046-P3`).

  * `eval fuel env e` is total: it recurses structurally on `fuel`, and every loop runs at most
    `fuel` iterations, so running out of fuel is an explicit `Signal.outOfFuel`, never a hang.
  * State is a heap of mutable cells (`def`/`var` slots, parameters, loop variables, catch
    variables); environments map names to cells, so closures share captured variables.
  * A block allocates the cells of the names it declares on entry (hoisting, as
    `BlockScopes`/`Namespace.child` do), so a closure may call a function defined after it.
  * Non-local control (`return`, `break`, `continue`, `throw`) are `Signal`s of an
    `ExceptT` over the heap state: side effects made before a signal are kept.
  * Classes and instances live in the world beside the heap (`ClassInfo`, `Obj`): an instance
    holds one slot per member of its class's layout, empty until its definition runs; `this` and
    the enclosing class (`$class`, for `super`) are ordinary environment entries.
  * `try`/`catch`/`finally` follows `Interpreter.visitTryExpression`: an exception escaping the
    `try`/`catch` part is the primary one, and anything `finally` throws on top of it is
    suppressed; otherwise `finally`'s own signal wins.
-/
import BabbleFormal.Core.Value

namespace BabbleFormal.Core

structure Cell where
  val : Option Value := none
  ty : Option Ty := none
  deriving Inhabited

/-- A class, record, object class or interface (`BabbleClass`, `BabbleInterface`). -/
structure ClassInfo where
  cdef : ClassDef
  /-- The environment the class expression was evaluated in: its constructors' closure. -/
  env : Env
  /-- The Babble interfaces it implements or extends. -/
  parents : List Nat
  /-- The cells of its static members. -/
  statics : List (String × Nat) := []
  /-- An interface's own defaults, by member name (`none` for an abstract requirement). -/
  defaults : List (String × Option Value) := []
  /-- A class's default methods inherited from its interfaces (`BabbleClass.defaultMethod`). -/
  inherited : List (String × Value) := []
  /-- An enum's constants by name, aliases included (`valueOf`). -/
  byName : List (String × Value) := []
  /-- An enum's canonical constants in declaration order (`values`, `fromValue`). -/
  canonical : List Value := []
  deriving Inhabited

/-- An instance (`InterpretedInstance`): one slot per member of its class's layout, `none` until
its definition runs, and whether its outermost constructor is still running. -/
structure Obj where
  cls : Nat
  vals : Array (Option Value)
  initializing : Bool := true
  deriving Inhabited

structure World where
  heap : Array Cell := #[]
  classes : Array ClassInfo := #[]
  objs : Array Obj := #[]
  out : String := ""
  nextId : Nat := 1
  /-- Nesting of function invocations (self tail calls do not nest). -/
  depth : Nat := 0
  deriving Inhabited

/-- Invocations may nest this deep before `StackOverflowError`, as the JVM's stack bounds
Babble's. Programs in the specifications nest at most a few hundred calls outside of self tail
calls (`BIP024`), and overflow tests recurse a million times. -/
def maxCallDepth : Nat := 3000

abbrev EvalM := ExceptT Signal (StateM World)

namespace EvalM

def stuck (msg : String) : EvalM α := throw (.stuck msg)

def liftOp (r : OpResult) : EvalM Value := do
  match r with
  | .ok v => pure v
  | .error (.exn e) =>
    -- Fresh identity for each run-time exception.
    let id ← freshId
    throw (.exn { e with id })
  | .error s => throw s
where
  freshId : EvalM Nat := modifyGet fun w => (w.nextId, { w with nextId := w.nextId + 1 })

def freshId : EvalM Nat := modifyGet fun w => (w.nextId, { w with nextId := w.nextId + 1 })

def alloc (c : Cell) : EvalM Nat :=
  modifyGet fun w => (w.heap.size, { w with heap := w.heap.push c })

def readCell (a : Nat) : EvalM Cell := do
  match (← get).heap[a]? with
  | some c => pure c
  | none => stuck s!"dangling address {a}"

def writeCell (a : Nat) (c : Cell) : EvalM Unit :=
  modify fun w => { w with heap := w.heap.set! a c }

def emit (s : String) : EvalM Unit := modify fun w => { w with out := w.out ++ s }

/-- Run `m`, turning its signal (if any) into a value; the state changes are kept. -/
def observe (m : EvalM α) : EvalM (Except Signal α) :=
  tryCatch (Except.ok <$> m) (fun s => pure (.error s))

def lookup (env : Env) (x : String) : EvalM Value := do
  match env.lookup x with
  | some a =>
    match (← readCell a).val with
    | some v => pure v
    | none => stuck s!"{x} is used before it is initialized"
  | none =>
    match Builtin.ofName? x with
    | some b => pure (.builtin b)
    | none => stuck s!"No such name: {x}"

def throwExn (cls : String) (msg : Option String) (isError := false) : EvalM α := do
  throw (.exn { id := ← freshId, cls, msg, isError })

/-- A `BabbleException` with message `msg`. -/
def throwBabble (msg : String) : EvalM α := throwExn babbleExceptionClass (some msg)

def getClass (id : Nat) : EvalM ClassInfo := do
  match (← get).classes[id]? with
  | some c => pure c
  | none => stuck s!"dangling class {id}"

def setClass (id : Nat) (c : ClassInfo) : EvalM Unit :=
  modify fun w => { w with classes := w.classes.set! id c }

def getObj (id : Nat) : EvalM Obj := do
  match (← get).objs[id]? with
  | some o => pure o
  | none => stuck s!"dangling instance {id}"

def setObj (id : Nat) (o : Obj) : EvalM Unit :=
  modify fun w => { w with objs := w.objs.set! id o }

end EvalM

open EvalM

def liftExcept {α} (r : Except Signal α) : EvalM α :=
  match r with
  | .ok v => pure v
  | .error s => throw s

/-- Whether a `catch` clause of type `ty` catches `e` (`Throwables.matchesCatch`): without a type
(or `any`), every non-`Error`; `exception`, a `BabbleException`; a Java class name, its
subclasses. -/
def catches (ty : Option Ty) (e : ExnVal) : Bool :=
  match ty with
  | none => !e.isError
  | some .exception => e.cls == babbleExceptionClass
  | some (.other "any") => !e.isError
  | some (.other n) => (e.cls :: superclasses e.cls).any fun c => c == n || c.endsWith ("." ++ n)
  | some _ => false

/-- The integral bounds of a range value. -/
def rangeBounds : Value → Option (Int × Int × Bool)
  | .range lo hi incl isLong => some (lo, (if incl then hi else hi - 1), isLong)
  | _ => none

/-- `BabbleInterface.findDefault`: the default `name` of interface `id`: its own, if it declares
`name` (`none` when abstract), otherwise the first of its parents'. -/
def findDefault : Nat → Array ClassInfo → Nat → String → Option Value
  | 0, _, _, _ => none
  | k + 1, cs, id, name =>
    match cs[id]? with
    | none => none
    | some ci =>
      if ci.cdef.members.any (·.name == name) then (ci.defaults.lookup name).join
      else ci.parents.findSome? fun p => findDefault k cs p name

/-- Add the entries of `more` whose names `acc` lacks (`Map.putIfAbsent`). -/
def putAbsent (acc more : List (String × Value)) : List (String × Value) :=
  acc ++ more.filter fun (n, _) => !acc.any (·.1 == n)

/-- `BabbleInterface.collectDefaults`: every default interface `id` provides, its own members
hiding inherited ones. -/
def collectDefaults : Nat → Array ClassInfo → Nat → List (String × Value)
  | 0, _, _ => []
  | k + 1, cs, id =>
    match cs[id]? with
    | none => []
    | some ci =>
      let inherited := ci.parents.foldl (fun acc p => putAbsent acc (collectDefaults k cs p)) []
      let own := ci.defaults.filterMap fun (n, v) => v.map (n, ·)
      putAbsent (inherited.filter fun (n, _) => !ci.cdef.members.any (·.name == n)) own

/-- The slot of member `name` in a class layout. -/
def memberIndex (layout : List MemberInfo) (name : String) : Option (Nat × MemberInfo) :=
  (layout.zipIdx.find? (·.1.name == name)).map fun (m, i) => (i, m)

/-- Whether an expression is `this`: its members are then accessed as the instance's own. -/
def Expr.isThis : Expr → Bool
  | .var "this" => true
  | _ => false

/-- `DynamicInstance.getMember` / `BabbleType.getMember`: a member of an instance or a static
member of a class; methods come bound to their receiver. `own` is set for `this.name`. -/
def getMember (recv : Value) (name : String) (own : Bool) : EvalM Value := do
  let bind (v : Value) : EvalM Value := match v with
    | .closure fid f env => pure (.bound recv name fid f env)
    | _ => stuck "unsupported in Babble Core: overloaded method"
  match recv with
  | .obj id =>
    let o ← getObj id
    let ci ← getClass o.cls
    match memberIndex ci.cdef.layout name with
    | none =>
      if ci.cdef.kind == .enum && (name == "toString" || name == "compareTo") then
        return .native recv name
      match ci.inherited.lookup name with
      | some f => bind f
      | none => throwBabble s!"No such member: {name}"
    | some (i, m) =>
      if m.priv && !own then throwBabble s!"{name} is private"
      match o.vals[i]?.join with
      | none => throwBabble s!"Member used before definition: {name}"
      | some v => if m.isMethod then bind v else pure v
  | .cls id =>
    let ci ← getClass id
    if ci.cdef.kind == .enum then
      if name == "values" then stuck "unsupported in Babble Core: enum values() list"
      if name == "valueOf" || (name == "fromValue" && ci.cdef.valued) then
        return .native recv name
    match ci.cdef.statics.find? (·.name == name), ci.statics.lookup name with
    | some m, some a =>
      if m.priv && !own then throwBabble s!"{name} is private"
      match (← readCell a).val with
      | none => throwBabble s!"Member used before definition: {name}"
      | some v => if m.isMethod then bind v else pure v
    | _, _ =>
      match ci.byName.lookup name with
      | some c => pure c
      | none => throwBabble s!"No such member: {name}"
  | v => stuck s!"unsupported in Babble Core: member {name} of {v.typeName}"

/-- `DynamicInstance.setMember` / `BabbleType.setMember`; returns the stored (widened) value.
An instance's own members are writable while its constructor runs. -/
def setMember (recv : Value) (name : String) (v : Value) (own : Bool) : EvalM Value := do
  match recv with
  | .obj id =>
    let o ← getObj id
    let ci ← getClass o.cls
    match memberIndex ci.cdef.layout name with
    | none =>
      if (ci.inherited.lookup name).isSome then throwBabble s!"Cannot assign method: {name}"
      throwBabble s!"No such member: {name}"
    | some (i, m) =>
      if m.priv && !own then throwBabble s!"{name} is private"
      if m.isMethod then throwBabble s!"Cannot assign method: {name}"
      let v := v.widen m.ty
      unless own && o.initializing do
        if ci.cdef.kind == .record then throwBabble s!"Value members are read-only: {name}"
        if !m.mutable then throwBabble s!"Cannot assign to def member: {name}"
        if (o.vals[i]?.join).isNone then throwBabble s!"Member used before definition: {name}"
      setObj id { o with vals := o.vals.set! i (some v) }
      pure v
  | .cls id =>
    let ci ← getClass id
    match ci.cdef.statics.find? (·.name == name), ci.statics.lookup name with
    | some m, some a =>
      if m.priv && !own then throwBabble s!"{name} is private"
      if m.isMethod then throwBabble s!"Cannot assign method: {name}"
      if !m.mutable then throwBabble s!"Cannot assign to def member: {name}"
      let cell ← readCell a
      if cell.val.isNone then throwBabble s!"Member used before definition: {name}"
      let v := v.widen m.ty
      writeCell a { cell with val := some v }
      pure v
    | _, _ => throwBabble s!"No such member: {name}"
  | v => stuck s!"unsupported in Babble Core: assignment to a member of {v.typeName}"

/-- `Double.compare(x, y) == 0`: `NaN` equals itself and `-0.0` differs from `0.0`. -/
def totalEq (x y : Float) : Bool :=
  (x.isNaN && y.isNaN) || (x == y && (x != 0.0 || 1.0 / x == 1.0 / y))

mutual

/-- `Operators.equal`: a record equals another of the same class whose fields are structurally
equal (`InterpretedInstance.equals`); other instances are equal only to themselves. -/
def eqV : Nat → Value → Value → EvalM Bool
  | 0, _, _ => throw .outOfFuel
  | k + 1, a, b =>
    match a, b with
    | .obj x, .obj y => do
      let ox ← getObj x
      let ci ← getClass ox.cls
      if ci.cdef.kind != .record then return x == y
      let oy ← getObj y
      if oy.cls != ox.cls then return false
      let mut same := true
      for (m, i) in ci.cdef.layout.zipIdx do
        if !m.isMethod then
          match ox.vals[i]?.join, oy.vals[i]?.join with
          | some u, some v => if !(← structEqV k u v) then same := false
          | none, none => pure ()
          | _, _ => same := false
      return same
    | .obj _, _ | _, .obj _ => pure false
    | _, _ => pure (valueEq a b)

/-- `Operators.structuralEqual`: numbers by total order, other values as `equal`. -/
def structEqV : Nat → Value → Value → EvalM Bool
  | 0, _, _ => throw .outOfFuel
  | k + 1, a, b =>
    match a.num?, b.num? with
    | some (.i _ x), some (.i _ y) => pure (x == y)
    | some x, some y => pure (totalEq x.toDouble y.toDouble)
    | _, _ => eqV k a b

end

/-- The method an arithmetic or bitwise operator calls on an instance (`Operators.method`). -/
def BinOp.method? : BinOp → Option String
  | .add => some "plus" | .sub => some "minus" | .mul => some "times" | .div => some "div"
  | .floorDiv => some "floorDiv" | .mod => some "mod"
  | .bitAnd => some "bitAnd" | .bitOr => some "bitOr" | .bitXor => some "bitXor"
  | .shl => some "shl" | .shr => some "shr" | .ushr => some "ushr"
  | _ => none

def noSite : Site := { line := 0, argTexts := [] }

mutual

/-- The evaluator. -/
def eval : Nat → Env → Expr → EvalM Value
  | 0, _, _ => throw .outOfFuel
  | n + 1, env, e =>
    match e with
    | .lit l =>
      match l with
      | .null => pure .null
      | .bool b => pure (.bool b)
      | .int i =>
        if InRange .i32 i then pure (.int i) else stuck s!"Integer out of range: {i}"
      | .long i =>
        if InRange .i64 i then pure (.long i) else stuck s!"Long out of range: {i}"
      | .double f => pure (.double f)
      | .str s => pure (.str s)
    | .var x => lookup env x
    | .recurse => lookup env "recurse"
    | .selfCall args _ => do
      let mut vals : Array (Option String × Value) := #[]
      for arg in args do
        vals := vals.push (arg.name, ← eval n env arg.value)
      throw (.tailCall vals)
    | .decl _ name ty value => do
      let v ← match value with
        | some ve => eval n env ve
        | none => pure .null
      let v := v.widen ty
      if name == "_" then return v
      match env.lookup name with
      | some a => writeCell a { val := some v, ty }; pure v
      | none => stuck s!"{name} is not declared in this scope"
    | .assign name op value => do
      let some a := env.lookup name | stuck s!"No such variable: {name}"
      let cell ← readCell a
      -- For `x op= v`, `x` is read before `v` is evaluated.
      let cur ← match op, cell.val with
        | some _, some c => pure c
        | some _, none => stuck s!"{name} is used before it is initialized"
        | none, _ => pure .null
      let v ← eval n env value
      let v ← match op with
        | some o => binM n o cur v
        | none => pure v
      let v := v.widen cell.ty
      writeCell a { cell with val := some v }
      pure v
    | .unary op a => do
      let v ← eval n env a
      match v, op with
      -- `-a` is `a.neg()` and `~a` is `a.bitNot()` on an instance.
      | .obj _, .neg => callValue n (← getMember v "neg" false) #[] noSite
      | .obj _, .bitNot => callValue n (← getMember v "bitNot" false) #[] noSite
      | _, _ => liftOp (unOp op v)
    | .binary op a b => do
      let x ← eval n env a
      let y ← eval n env b
      binM n op x y
    | .and a b => do
      if (← eval n env a).truthy then pure (.bool (← eval n env b).truthy) else pure (.bool false)
    | .or a b => do
      if (← eval n env a).truthy then pure (.bool true) else pure (.bool (← eval n env b).truthy)
    | .range a b incl => do
      let x ← eval n env a
      let y ← eval n env b
      match x, y with
      | .int lo, .int hi => pure (.range lo hi incl false)
      | .int lo, .long hi | .long lo, .int hi | .long lo, .long hi => pure (.range lo hi incl true)
      | _, _ => stuck s!"unsupported in Babble Core: range of {x.typeName}"
    | .nullCoalesce a b => do
      let x ← eval n env a
      match x with
      | .null => eval n env b
      | _ => pure x
    | .isIn x r negated => do
      let v ← eval n env x
      let rv ← eval n env r
      let some (lo, hi, _) := rangeBounds rv | stuck s!"unsupported in Babble Core: in {rv.typeName}"
      let inside := match v with
        | .int i | .long i => decide (lo ≤ i ∧ i ≤ hi)
        | _ => false
      pure (.bool (if negated then !inside else inside))
    | .ite c t el => do
      if (← eval n env c).truthy then eval n env t
      else match el with
        | some ee => eval n env ee
        | none => pure .null
    | .while c body => do
      let mut result := Value.null
      let mut done := false
      for _ in [0:n] do
        if !(← eval n env c).truthy then
          done := true
          break
        match ← observe (eval n env body) with
        | .ok v => result := v
        | .error .cont => pure ()
        | .error (.brk v) =>
          result := v
          done := true
          break
        | .error s => throw s
      if done then pure result else throw .outOfFuel
    | .forIn name iterable body => do
      let it ← eval n env iterable
      let some (lo, hi, isLong) := rangeBounds it
        | stuck s!"unsupported in Babble Core: for over {it.typeName}"
      let mut result := Value.null
      let mut i := lo
      let mut done := false
      for _ in [0:n] do
        if i > hi then
          done := true
          break
        -- A fresh cell per iteration: closures capture this iteration's value.
        let a ← alloc { val := some (if isLong then .long i else .int i) }
        match ← observe (eval n ((name, a) :: env) body) with
        | .ok v => result := v
        | .error .cont => pure ()
        | .error (.brk v) =>
          result := v
          done := true
          break
        | .error s => throw s
        i := i + 1
      if done then pure result else throw .outOfFuel
    | .block decls stmts => do
      let mut env' := env
      for d in decls do
        let a ← alloc {}
        env' := (d, a) :: env'
      let mut last := Value.null
      for s in stmts do
        last ← eval n env' s
      pure last
    | .fn f => do
      let id ← freshId
      pure (.closure id f env)
    | .call callee args site => do
      let fv ← eval n env callee
      let mut vals : Array (Option String × Value) := #[]
      for arg in args do
        vals := vals.push (arg.name, ← eval n env arg.value)
      callValue n fv vals site
    | .ret v => do throw (.ret (← eval n env v))
    | .brk v => do
      let r ← match v with
        | some ve => eval n env ve
        | none => pure .null
      throw (.brk r)
    | .cont => throw .cont
    | .throw v => do
      match ← eval n env v with
      | .exn ex => throw (.exn ex)
      | other => stuck s!"Type error: cannot throw {other.typeName}"
    | .tryCatch body clauses fin => do
      let r ← observe (eval n env body)
      -- The first matching clause handles an exception.
      let r ← match r with
        | .error (.exn ex) =>
          match clauses.find? (fun c => catches c.ty ex) with
          | some c => do
            let env' ← match c.name with
              | some nm => do
                let a ← alloc { val := some (.exn ex) }
                pure ((nm, a) :: env)
              | none => pure env
            observe (eval n env' c.handler)
          | none => pure r
        | _ => pure r
      match fin with
      | none => liftExcept r
      | some fe =>
        match r with
        | .error (.exn ex) =>
          -- Primary exception: whatever `finally` throws is suppressed.
          let _ ← observe (eval n env fe)
          throw (.exn ex)
        | _ =>
          let _ ← eval n env fe
          liftExcept r
    | .classE c => defineClass n env c
    | .member o name safe => do
      let v ← eval n env o
      match v, safe with
      | .null, true => pure .null
      | _, _ => getMember v name o.isThis
    | .setMember o name op value => do
      -- The receiver is evaluated first, and for `op=` the member is read before the value.
      let recv ← eval n env o
      let own := o.isThis
      let cur ← match op with
        | some _ => some <$> getMember recv name own
        | none => pure none
      let v ← eval n env value
      let v ← match op, cur with
        | some o, some c => binM n o c v
        | _, _ => pure v
      setMember recv name v own
    | .superCall qual name args site => do
      let thisV ← lookup env "this"
      let .cls cur ← lookup env "$class" | stuck "super outside of a class"
      let w ← get
      let target ← match qual with
        | some q => do
          match ← lookup env q with
          | .cls t => pure t
          | _ => stuck s!"unsupported in Babble Core: super({q})"
        | none => do
          let ci ← getClass cur
          match ci.parents.filter (fun p => (findDefault w.classes.size w.classes p name).isSome) with
          | [t] => pure t
          | _ => stuck s!"Ambiguous or missing super.{name}"
      let mut vals : Array (Option String × Value) := #[]
      for arg in args do
        vals := vals.push (arg.name, ← eval n env arg.value)
      match findDefault (← get).classes.size (← get).classes target name with
      | some (.closure fid f cenv) => callValue n (.bound thisV name fid f cenv) vals site
      | some _ => stuck "unsupported in Babble Core: overloaded default"
      | none => throwBabble s!"No default {name} to call"

/-- Call a function, method, builtin or class (a constructor call) on evaluated arguments. -/
def callValue : Nat → Value → Array (Option String × Value) → Site → EvalM Value
  | 0, _, _, _ => throw .outOfFuel
  | n + 1, fv, vals, site =>
    match fv with
    | .closure _ f cenv => callClosure n fv f cenv vals
    | .bound recv _ _ f cenv => do
      -- A bound method runs with `this` as its receiver (interface defaults need it).
      let a ← alloc { val := some recv }
      callClosure n fv f (("this", a) :: cenv) vals
    | .cls id => construct n id vals
    | .native recv name => do
      let args := vals.toList.map (·.2)
      if vals.any (·.1.isSome) then stuck s!"unsupported in Babble Core: named arguments to {name}"
      match recv, name, args with
      | _, "toString", [] => pure (.str (← showV n recv))
      | .obj a, "compareTo", [.obj b] => do
        let oa ← getObj a
        let ob ← getObj b
        if oa.cls != ob.cls then stuck "Cannot compare constants of different enums"
        match (oa.vals[1]?.join : Option Value), (ob.vals[1]?.join : Option Value) with
        | some (.int x), some (.int y) => pure (.int (x - y))
        | _, _ => stuck "enum constant without an ordinal"
      | .cls c, "valueOf", [.str s] => pure (((← getClass c).byName.lookup s).getD .null)
      | .cls c, "fromValue", [v] => do
        for k in (← getClass c).canonical do
          if let .obj kid := k then
            if let some cv := (← getObj kid).vals[2]?.join then
              if ← structEqV n cv v then return k
        pure .null
      | _, _, _ => stuck s!"unsupported in Babble Core: built-in method {name}"
    | .builtin b => do
      if vals.any (·.1.isSome) then stuck s!"unsupported in Babble Core: named arguments to {b.name}"
      let vs := vals.toList.map (·.2)
      let showAll (vs : List Value) : EvalM String := do
        let mut out := ""
        for v in vs do
          out := out ++ (← showV n v)
        pure out
      match b with
      | .print => emit (← showAll vs); pure .null
      | .println => emit ((← showAll vs) ++ "\n"); pure .null
      | .discard => pure .null
      | .assert =>
        match vs with
        | [c] => do
          unless c.truthy do
            throwBabble s!"Assertion failed at line {site.line}: {site.argTexts.headD ""}"
          pure (.bool true)
        | [c, m] => do
          unless c.truthy do
            let msg ← match m with
              | .null => pure s!"Assertion failed at line {site.line}: {site.argTexts.headD ""}"
              | m => showV n m
            throwBabble msg
          pure (.bool true)
        | _ => stuck "assert takes 1 or 2 arguments"
      | .exception =>
        match vs with
        | [m] => pure (.exn { id := ← freshId, cls := babbleExceptionClass, msg := some (← showV n m) })
        | _ => stuck "unsupported in Babble Core: exception arity"
    | v => stuck s!"Not a function: {v.typeName}"

/-- Call closure `fv` (`f` over `cenv`): bounded nesting, and self tail calls
(`Signal.tailCall`) looping here with fresh activations (`BIP024-D5`). -/
def callClosure : Nat → Value → FnDef → Env → Array (Option String × Value) → EvalM Value
  | 0, _, _, _, _ => throw .outOfFuel
  | n + 1, fv, f, cenv, vals => do
    let w ← get
    if w.depth ≥ maxCallDepth then throwExn stackOverflowClass none (isError := true)
    set { w with depth := w.depth + 1 }
    let mut args := vals
    let mut result : Option (Except Signal Value) := none
    for _ in [0:n] do
      let r ← observe (invoke n fv f cenv args)
      match r with
      | .error (.tailCall next) => args := next
      | r =>
        result := some r
        break
    modify fun w => { w with depth := w.depth - 1 }
    match result with
    | some r => liftExcept r
    | none => throw .outOfFuel

/-- One activation of closure `fv` (`f` over `cenv`) on `vals`: binds the parameters (named
arguments by name, defaults evaluated in order), runs the body, and widens the result. -/
def invoke : Nat → Value → FnDef → Env → Array (Option String × Value) → EvalM Value
  | 0, _, _, _, _ => throw .outOfFuel
  | n + 1, fv, f, cenv, vals => do
    let positional := vals.toList.filterMap fun (nm, v) => if nm.isNone then some v else none
    let named := vals.toList.filterMap fun (nm, v) => nm.map (·, v)
    if positional.length > f.params.length then
      stuck s!"too many arguments: {positional.length} for {f.params.length}"
    if named.any (fun (nm, _) => !f.params.any (·.name == nm)) then
      stuck "unsupported in Babble Core: named argument resolved through a function type"
    let self ← alloc { val := some fv }
    let mut fenv : Env := ("recurse", self) :: cenv
    let mut idx := 0
    for p in f.params do
      let v ← match positional[idx]?, named.lookup p.name with
        | some v, _ => pure v
        | none, some v => pure v
        | none, none =>
          match p.default with
          | some dflt => eval n fenv dflt
          | none => stuck s!"missing argument {p.name}"
      let a ← alloc { val := some (v.widen p.ty), ty := p.ty }
      fenv := (p.name, a) :: fenv
      idx := idx + 1
    match ← observe (eval n fenv f.body) with
    | .ok v => pure (if f.voidRet then .null else v.widen f.ret)
    | .error (.ret v) => pure (v.widen f.ret)
    | .error .cont | .error (.brk _) => stuck "break or continue outside of a loop"
    | .error s => throw s

/-- An arithmetic, bitwise or comparison operator: on an instance, an arithmetic or bitwise
operator calls its operator method (`a + b` is `a.plus(b)`); `==` compares records
structurally; `string + x` formats `x` as `String.valueOf` does. -/
def binM : Nat → BinOp → Value → Value → EvalM Value
  | 0, _, _, _ => throw .outOfFuel
  | n + 1, op, a, b => do
    match op with
    | .eq => return .bool (← eqV n a b)
    | .ne => return .bool !(← eqV n a b)
    | _ => pure ()
    match a, b with
    | .obj _, _ =>
      match op.method? with
      | some m => callValue n (← getMember a m false) #[(none, b)] noSite
      | none =>
        -- Enum constants are ordered by declaration (`BIP056-D6`).
        match ← callValue n (.native a "compareTo") #[(none, b)] noSite with
        | .int c => liftOp (binOp op (.int c) (.int 0))
        | _ => stuck "unsupported in Babble Core: comparison of instances"
    | .str s, .obj _ | .str s, .cls _ =>
      if op == .add then return .str (s ++ (← showV n b))
      liftOp (binOp op a b)
    | _, _ => liftOp (binOp op a b)

/-- `String.valueOf`: an instance's zero-argument `toString` method if it has one, a record's
public fields, or a class's name. -/
def showV : Nat → Value → EvalM String
  | 0, _ => throw .outOfFuel
  | n + 1, v => do
    match v with
    | .obj id =>
      let o ← getObj id
      let ci ← getClass o.cls
      let ts : Option Value := match memberIndex ci.cdef.layout "toString" with
        | some (i, m) => if m.isMethod then o.vals[i]?.join else none
        | none => ci.inherited.lookup "toString"
      match ts with
      | some (.closure fid f env) =>
        if f.params.all (·.default.isSome) then
          return ← showV n (← callValue n (.bound v "toString" fid f env) #[] noSite)
      | _ => pure ()
      if ci.cdef.kind == .enum then
        match (o.vals[0]?.join : Option Value) with
        | some (.str s) => return s
        | _ => stuck "enum constant without a name"
      if ci.cdef.kind != .record || ci.cdef.name.isEmpty then
        stuck "unsupported in Babble Core: identity hash code"
      let mut fields : List String := []
      for (m, i) in ci.cdef.layout.zipIdx do
        if !m.isMethod && !m.priv then
          match o.vals[i]?.join with
          | some fv =>
            let shown ← showV n fv
            fields := fields ++ [m.name ++ ": " ++ shown]
          | none => stuck "unsupported in Babble Core: undefined record field"
      pure (ci.cdef.name ++ "(" ++ ", ".intercalate fields ++ ")")
    | .cls id =>
      let ci ← getClass id
      if ci.cdef.name.isEmpty then stuck "unsupported in Babble Core: anonymous class name"
      let word := if ci.cdef.kind == .iface then "interface " else "class "
      pure (word ++ ci.cdef.name)
    | v => pure v.format

/-- Evaluate a class expression (`Classes.newClass`): resolve its interfaces, store an
interface's defaults (evaluated once, with no `this`), run the `static` block with `this` the
class, and construct an `object`'s single instance. -/
def defineClass : Nat → Env → ClassDef → EvalM Value
  | 0, _, _ => throw .outOfFuel
  | n + 1, env, c => do
    let mut parents : List Nat := []
    for p in c.parents do
      match ← lookup env p with
      | .cls pid => parents := parents ++ [pid]
      | _ => stuck s!"unsupported in Babble Core: interface {p}"
    let w ← get
    let id := w.classes.size
    let names := c.layout.map (·.name)
    let inherited := if c.kind == .iface then [] else
      (parents.foldl (fun acc p => putAbsent acc (collectDefaults w.classes.size w.classes p)) [])
        |>.filter fun (nm, _) => !names.contains nm
    modify fun w => { w with classes := w.classes.push { cdef := c, env, parents, inherited } }
    let clsA ← alloc { val := some (.cls id) }
    if c.kind == .iface then
      let ienv := ("$class", clsA) :: env
      let mut defaults : List (String × Option Value) := []
      for m in c.members do
        match m.value with
        | some e => defaults := defaults ++ [(m.name, some (← eval n ienv e))]
        | none => defaults := defaults ++ [(m.name, none)]
      setClass id { (← getClass id) with defaults }
    let mut senv : Env := ("this", clsA) :: ("$class", clsA) :: env
    let mut cells : List (String × Nat) := []
    if c.kind == .enum then
      -- `EnumInterpreter`: methods are evaluated once, then the constants in declaration order;
      -- constant initializers and the static block see the earlier constants by name.
      let menv := ("$class", clsA) :: env
      let mut methods : List Value := []
      for m in c.members do
        if m.isMethod then
          match m.value with
          | some e => methods := methods ++ [← eval n menv e]
          | none => pure ()
      let mut byName : List (String × Value) := []
      let mut canonical : List Value := []
      let mut ordinal : Int := 0
      for m in c.members do
        if m.isMethod then continue
        let target := match m.value with
          | some (.var t) => byName.lookup t
          | _ => none
        let k ← match target with
          | some k => pure k
          | none => do
            let val ← if c.valued then
                match m.value with
                | some e => pure [← eval n senv e]
                | none => stuck s!"Enum constant {m.name} must specify a value"
              else pure []
            for prev in canonical do
              if let .obj pid := prev then
                if let some pv := (← getObj pid).vals[2]?.join then
                  if let [v] := val then
                    if ← structEqV n pv v then
                      throwBabble s!"Duplicate enum value: {← showV n v}"
            let vals := #[some (.str m.name), some (.int ordinal)] ++ (val.map some).toArray
              ++ (methods.map some).toArray
            let oid ← modifyGet fun w =>
              (w.objs.size, { w with objs := w.objs.push { cls := id, vals, initializing := false } })
            ordinal := ordinal + 1
            canonical := canonical ++ [.obj oid]
            pure (Value.obj oid)
        byName := byName ++ [(m.name, k)]
        let a ← alloc { val := some k }
        senv := (m.name, a) :: senv
      setClass id { (← getClass id) with byName, canonical }
    -- Statics are declared up front, so reading one before its definition runs is an error.
    for m in c.statics do
      cells := cells ++ [(m.name, ← alloc { ty := m.ty })]
    setClass id { (← getClass id) with statics := cells }
    for m in c.statics do
      match m.value, cells.lookup m.name with
      | some e, some a =>
        let v ← eval n senv e
        writeCell a { val := some (v.widen m.ty), ty := m.ty }
      | _, _ => pure ()
    if c.kind == .object then instantiate n id #[] else pure (.cls id)

/-- A constructor call `C(args)` (`BabbleClass.call`). -/
def construct : Nat → Nat → Array (Option String × Value) → EvalM Value
  | 0, _, _ => throw .outOfFuel
  | n + 1, id, vals => do
    let ci ← getClass id
    match ci.cdef.kind with
    | .iface => stuck s!"{ci.cdef.name} is not callable"
    | .enum => stuck s!"Cannot instantiate enum: {ci.cdef.name}"
    | .object => throwBabble "object literals cannot be constructed again"
    | _ => instantiate n id vals

/-- Run the primary constructor (`InterpretedClassBody.constructAt`) in a scope where `this` is
the new instance: bind the parameters (members go to their slots, plain ones are local names),
run the member definitions top to bottom, then the `init` block. -/
def instantiate : Nat → Nat → Array (Option String × Value) → EvalM Value
  | 0, _, _ => throw .outOfFuel
  | n + 1, id, vals => do
    let ci ← getClass id
    let layout := ci.cdef.layout
    let oid ← modifyGet fun w =>
      (w.objs.size, { w with objs := w.objs.push { cls := id, vals := .replicate layout.length none } })
    let thisA ← alloc { val := some (.obj oid) }
    let clsA ← alloc { val := some (.cls id) }
    let initSlot (name : String) (v : Value) : EvalM Unit := do
      match memberIndex layout name with
      | some (i, _) =>
        let o ← getObj oid
        setObj oid { o with vals := o.vals.set! i (some v) }
      | none => stuck s!"no slot for {name}"
    let body : EvalM Unit := do
      let positional := vals.toList.filterMap fun (nm, v) => if nm.isNone then some v else none
      let named := vals.toList.filterMap fun (nm, v) => nm.map (·, v)
      if positional.length > ci.cdef.params.length then
        stuck s!"too many arguments: {positional.length} for {ci.cdef.params.length}"
      if named.any (fun (nm, _) => !ci.cdef.params.any (·.name == nm)) then
        stuck "unsupported in Babble Core: unknown named constructor argument"
      let mut scope : Env := ("this", thisA) :: ("$class", clsA) :: ci.env
      let mut idx := 0
      for p in ci.cdef.params do
        let v ← match positional[idx]?, named.lookup p.name with
          | some v, _ => pure v
          | none, some v => pure v
          | none, none =>
            match p.default with
            | some dflt => eval n scope dflt
            | none => stuck s!"missing argument {p.name}"
        let v := v.widen p.ty
        if ci.cdef.kind == .record || p.member.isSome then initSlot p.name v
        else if p.name != "_" then
          let a ← alloc { val := some v, ty := p.ty }
          scope := (p.name, a) :: scope
        idx := idx + 1
      for m in ci.cdef.members do
        match m.value with
        | some e => initSlot m.name ((← eval n scope e).widen m.ty)
        | none => pure ()
      match ci.cdef.init with
      | some b => discard (eval n scope b)
      | none => pure ()
    let r ← observe body
    let o ← getObj oid
    setObj oid { o with initializing := false }
    match r with
    | .ok _ => pure (.obj oid)
    | .error s => throw s

end

/-- How a program ends. -/
inductive Outcome where
  | ok (v : Value)
  /-- An uncaught exception, with the message the Babble CLI reports. -/
  | uncaught (msg : String)
  | outOfFuel
  | stuck (msg : String)
  | parseError (msg : String)
  deriving Inhabited

/-- The message the Babble CLI prints for an uncaught throwable: a `BabbleException`'s own
message, otherwise the throwable's `toString()`. -/
def uncaughtMessage (e : ExnVal) : String :=
  if e.cls == babbleExceptionClass then e.msg.getD e.cls
  else if e.cls == stackOverflowClass then "Stack overflow"
  else (Value.exn e).format

/-- Evaluate a program; returns its standard output and how it ended. -/
def runExpr (fuel : Nat) (prog : Expr) : String × Outcome :=
  let (r, w) := (eval fuel [] prog).run.run {}
  let outcome := match r with
    | .ok v => .ok v
    | .error (.exn e) => .uncaught (uncaughtMessage e)
    | .error .outOfFuel => .outOfFuel
    | .error (.stuck m) => .stuck m
    | .error (.ret _) => .stuck "return outside of a function"
    | .error (.brk _) | .error .cont => .stuck "break or continue outside of a loop"
    | .error (.tailCall _) => .stuck "tail call outside of a function"
  (w.out, outcome)

end BabbleFormal.Core
