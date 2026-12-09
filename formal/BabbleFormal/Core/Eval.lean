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

structure World where
  heap : Array Cell := #[]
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

end EvalM

open EvalM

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
        | some o => liftOp (binOp o cur v)
        | none => pure v
      let v := v.widen cell.ty
      writeCell a { cell with val := some v }
      pure v
    | .unary op a => do liftOp (unOp op (← eval n env a))
    | .binary op a b => do
      let x ← eval n env a
      let y ← eval n env b
      liftOp (binOp op x y)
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
      match fv with
      | .closure _ f cenv =>
        let w ← get
        if w.depth ≥ maxCallDepth then throwExn stackOverflowClass none (isError := true)
        set { w with depth := w.depth + 1 }
        -- Self tail calls (`Signal.tailCall`) loop here with fresh activations (`BIP024-D5`).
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
      | .builtin b =>
        if vals.any (·.1.isSome) then stuck s!"unsupported in Babble Core: named arguments to {b.name}"
        let vs := vals.toList.map (·.2)
        match b with
        | .print => emit (String.join (vs.map Value.format)); pure .null
        | .println => emit (String.join (vs.map Value.format) ++ "\n"); pure .null
        | .discard => pure .null
        | .assert =>
          match vs with
          | [c] => do
            unless c.truthy do
              throwExn babbleExceptionClass
                (some s!"Assertion failed at line {site.line}: {site.argTexts.headD ""}")
            pure (.bool true)
          | [c, m] => do
            unless c.truthy do
              let msg := match m with
                | .null => s!"Assertion failed at line {site.line}: {site.argTexts.headD ""}"
                | m => m.format
              throwExn babbleExceptionClass (some msg)
            pure (.bool true)
          | _ => stuck "assert takes 1 or 2 arguments"
        | .exception =>
          match vs with
          | [m] => pure (.exn { id := ← freshId, cls := babbleExceptionClass, msg := some m.format })
          | _ => stuck "unsupported in Babble Core: exception arity"
      | v => stuck s!"Not a function: {v.typeName}"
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
where
  liftExcept {α} (r : Except Signal α) : EvalM α :=
    match r with
    | .ok v => pure v
    | .error s => throw s
  /-- One activation of closure `fv` (`f` over `cenv`) on `vals`: binds the parameters (named
  arguments by name, defaults evaluated in order), runs the body, and widens the result. -/
  invoke (n : Nat) (fv : Value) (f : FnDef) (cenv : Env) (vals : Array (Option String × Value)) :
      EvalM Value := do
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
    | .ok v => pure (v.widen f.ret)
    | .error (.ret v) => pure (v.widen f.ret)
    | .error .cont | .error (.brk _) => stuck "break or continue outside of a loop"
    | .error s => throw s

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
