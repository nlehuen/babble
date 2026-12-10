/-
  BabbleFormal.Core.Value
  Run-time values of Babble Core and the scalar operators of
  `org.babblelang.runtime.jvm.Operators` (`BIP046-P3`):

  * `int op int` stays `int` and `int op long`/`long op long` is `long`, both wrapping;
    any `double` operand makes the result `double`; `/` is always floating-point division;
  * `//` and `mod` are floored and integral-only, throwing `ArithmeticException: / by zero`;
  * `&`, `|`, `^` work on two `bool`s or two integers; shifts take their kind from the left
    operand and mask the distance;
  * `==` compares numbers by value across kinds (IEEE on `double`), other values by equality;
    `<` & co. compare numbers, strings and booleans;
  * `string + x` concatenates `x` formatted as `String.valueOf` does.
-/
import BabbleFormal.Core.Num
import BabbleFormal.Core.Double
import BabbleFormal.Core.Syntax

namespace BabbleFormal.Core

/-- Environments map names to heap addresses, innermost first. Closures capture them, so
captured variables are shared cells. -/
abbrev Env := List (String × Nat)

/-- A thrown Java throwable: its class, message, and whether it is a `java.lang.Error` (which a
`catch` without a type does not catch). -/
structure ExnVal where
  id : Nat
  cls : String
  msg : Option String
  isError : Bool := false
  deriving Repr, Inhabited

/-- `org.babblelang.runtime.jvm.BabbleException`, the class of `exception(...)`. -/
def babbleExceptionClass : String := "org.babblelang.runtime.jvm.BabbleException"

/-- `java.lang.StackOverflowError`: a call nesting deeper than `maxCallDepth`. -/
def stackOverflowClass : String := "java.lang.StackOverflowError"

/-- The superclasses of the throwables Babble Core raises, nearest first. -/
def superclasses (cls : String) : List String :=
  if cls == babbleExceptionClass || cls == "java.lang.ArithmeticException" then
    ["java.lang.RuntimeException", "java.lang.Exception", "java.lang.Throwable"]
  else if cls == stackOverflowClass then
    ["java.lang.VirtualMachineError", "java.lang.Error", "java.lang.Throwable"]
  else ["java.lang.Throwable"]

inductive Builtin where
  | print | println | assert | discard | exception
  deriving Repr, Inhabited, BEq, DecidableEq

def Builtin.name : Builtin → String
  | .print => "print"
  | .println => "println"
  | .assert => "assert"
  | .discard => "discard"
  | .exception => "exception"

def Builtin.ofName? : String → Option Builtin
  | "print" => some .print
  | "println" => some .println
  | "assert" => some .assert
  | "discard" => some .discard
  | "exception" => some .exception
  | _ => none

inductive Value where
  | null
  | bool (b : Bool)
  /-- An `int`, in `InRange .i32`. -/
  | int (i : Int)
  /-- A `long`, in `InRange .i64`. -/
  | long (i : Int)
  | double (f : Float)
  | str (s : String)
  /-- `lo..hi` (`inclusive`) or `lo..<hi`, over `int` or `long` (`isLong`). -/
  | range (lo hi : Int) (inclusive isLong : Bool)
  | closure (id : Nat) (f : FnDef) (env : Env)
  | builtin (b : Builtin)
  | exn (e : ExnVal)
  /-- A class, record or interface (the evaluator's `World.classes[id]`). -/
  | cls (id : Nat)
  /-- An instance of a class, record or object (`World.objs[id]`). -/
  | obj (id : Nat)
  /-- Method `name` bound to its receiver: an instance, or a class for a static method. -/
  | bound (recv : Value) (name : String) (fid : Nat) (f : FnDef) (env : Env)
  /-- A built-in method of `recv`: an enum constant's `toString` and `compareTo`, an enum's
  `valueOf` and `fromValue`. -/
  | native (recv : Value) (name : String)
  deriving Repr, Inhabited

/-- What the evaluator can stop with, besides a value. -/
inductive Signal where
  | ret (v : Value)
  | brk (v : Value)
  | cont
  /-- A self tail call (`Expr.selfCall`) with its arguments, run by the enclosing invocation. -/
  | tailCall (args : Array (Option String × Value))
  /-- A thrown exception, catchable by `try`. -/
  | exn (e : ExnVal)
  /-- The fuel ran out (a step bound, not a Babble behaviour). -/
  | outOfFuel
  /-- The program left Babble Core or was ill-typed: the Java front end would have rejected it,
  or it uses a feature this model does not cover. -/
  | stuck (msg : String)
  deriving Repr, Inhabited

namespace Value

def typeName : Value → String
  | .null => "null"
  | .bool _ => "bool"
  | .int _ => "int"
  | .long _ => "long"
  | .double _ => "double"
  | .str _ => "string"
  | .range .. => "range"
  | .closure .. | .builtin _ => "function"
  | .exn _ => "exception"
  | .cls _ => "class"
  | .obj _ => "object"
  | .bound .. | .native .. => "function"

/-- `ErrorFormat.format`, i.e. `String.valueOf`. -/
def format : Value → String
  | .null => "null"
  | .bool b => if b then "true" else "false"
  | .int i | .long i => toString i
  | .double f => Double.toJavaString f
  | .str s => s
  | .range lo hi incl _ => s!"{lo}{if incl then ".." else "..<"}{hi}"
  | .closure _ f _ => match f.name with
    | some n => s!"function {n}"
    | none => "function"
  | .builtin b => s!"function {b.name}"
  | .exn e => match e.msg with
    | some m => s!"{e.cls}: {m}"
    | none => e.cls
  -- Classes and instances are formatted by the evaluator, which sees their names and members.
  | .cls _ => "class"
  | .obj _ => "object"
  | .bound _ n .. | .native _ n => s!"bound function {n}"

/-- `Truth.test`: a boolean is itself, a number is true when non-zero, anything else when
non-null. -/
def truthy : Value → Bool
  | .null => false
  | .bool b => b
  | .int i | .long i => i != 0
  | .double f => !(f == 0.0)
  | _ => true

/-- Widening to a declared type (`int → long → double`), as `Interpreter.widen` does at
declarations, assignments, parameters and returns. -/
def widen (ty : Option Ty) (v : Value) : Value :=
  match ty, v with
  | some .long, .int i => .long i
  | some .double, .int i => .double (Double.ofInt i)
  | some .double, .long i => .double (Double.ofInt i)
  | _, v => v

end Value

/-- A numeric operand: integral of some kind, or `double`. -/
inductive Num where
  | i (k : IntKind) (v : Int)
  | d (f : Float)

def Value.num? : Value → Option Num
  | .int i => some (.i .i32 i)
  | .long i => some (.i .i64 i)
  | .double f => some (.d f)
  | _ => none

def Num.toDouble : Num → Float
  | .i _ v => Double.ofInt v
  | .d f => f

def Num.ofInt (k : IntKind) (v : Int) : Value :=
  match k with
  | .i32 => .int v
  | .i64 => .long v

abbrev OpResult := Except Signal Value

def stuck (msg : String) : Except Signal α := .error (.stuck msg)

/-- `java.lang.ArithmeticException: / by zero` (its id is assigned by the evaluator). -/
def divByZero : Signal := .exn { id := 0, cls := "java.lang.ArithmeticException", msg := "/ by zero" }

/-- The numeric operands of `op`, or `stuck` naming the first that is not a number. -/
def numOperands (op : String) (a b : Value) : Except Signal (Num × Num) :=
  match a.num?, b.num? with
  | some x, some y => .ok (x, y)
  | none, _ => stuck s!"Not a number: {a.typeName} operand of {op}"
  | _, none => stuck s!"Not a number: {b.typeName} operand of {op}"

/-- `+ - *`: integral pairs wrap in their joined kind, otherwise `double`. -/
def arith (op : String) (fi : IntKind → Int → Int → Int) (fd : Float → Float → Float)
    (a b : Value) : OpResult := do
  match ← numOperands op a b with
  | (.i k x, .i k' y) => let kk := k.join k'; pure (Num.ofInt kk (fi kk x y))
  | (x, y) => pure (.double (fd x.toDouble y.toDouble))

/-- Integral-only operators. -/
def integral (op : String) (a b : Value) : Except Signal (IntKind × Int × IntKind × Int) :=
  match a, b with
  | .int x, .int y => .ok (.i32, x, .i32, y)
  | .int x, .long y => .ok (.i32, x, .i64, y)
  | .long x, .int y => .ok (.i64, x, .i32, y)
  | .long x, .long y => .ok (.i64, x, .i64, y)
  | _, _ => stuck s!"Not an integer: {a.typeName} {op} {b.typeName}"

/-- Babble scalar equality (`Operators.equal`); instances compare by identity here, records
structurally in the evaluator. -/
def valueEq : Value → Value → Bool
  | .null, .null => true
  | .null, _ | _, .null => false
  | .bool x, .bool y => x == y
  | .str x, .str y => x == y
  | .range a b c d, .range a' b' c' d' => a == a' && b == b' && c == c' && d == d'
  | .closure x .., .closure y .. => x == y
  | .builtin x, .builtin y => x == y
  | .exn x, .exn y => x.id == y.id
  | .cls x, .cls y => x == y
  | .obj x, .obj y => x == y
  | .bound r _ f .., .bound r' _ f' .. => f == f' && valueEq r r'
  | .native r m, .native r' m' => m == m' && valueEq r r'
  | a, b => match a.num?, b.num? with
    | some (.i _ x), some (.i _ y) => x == y
    | some x, some y => x.toDouble == y.toDouble
    | _, _ => false

/-- `<`, `<=`, `>`, `>=` (`Operators.lt` & co.): `none` for an unordered pair (`NaN`). -/
def compare (a b : Value) : Except Signal (Option Ordering) :=
  match a.num?, b.num? with
  | some (.i _ x), some (.i _ y) => .ok (some (Ord.compare x y))
  | some x, some y =>
    let (x, y) := (x.toDouble, y.toDouble)
    .ok (if x < y then some .lt else if x == y then some .eq else if x > y then some .gt else none)
  | _, _ => match a, b with
    | .str x, .str y => .ok (some (Ord.compare x y))
    | .bool x, .bool y => .ok (some (Ord.compare x y))
    | _, _ => stuck s!"Not comparable: {a.typeName} and {b.typeName}"

/-- The binary operators. -/
def binOp (op : BinOp) (a b : Value) : OpResult := do
  match op with
  | .add =>
    match a with
    | .str s => pure (.str (s ++ b.format))
    | _ => arith "+" Int'.add (· + ·) a b
  | .sub => arith "-" Int'.sub (· - ·) a b
  | .mul => arith "*" Int'.mul (· * ·) a b
  | .div =>
    let (x, y) ← numOperands "/" a b
    pure (.double (x.toDouble / y.toDouble))
  | .floorDiv =>
    let (k, x, k', y) ← integral "//" a b
    match Int'.floorDiv (k.join k') x y with
    | some r => pure (Num.ofInt (k.join k') r)
    | none => throw divByZero
  | .mod =>
    let (k, x, k', y) ← integral "mod" a b
    match Int'.floorMod (k.join k') x y with
    | some r => pure (Num.ofInt (k.join k') r)
    | none => throw divByZero
  | .shl => let (k, x, _, y) ← integral "<<" a b; pure (Num.ofInt k (Int'.shl k x y))
  | .shr => let (k, x, _, y) ← integral ">>" a b; pure (Num.ofInt k (Int'.shr k x y))
  | .ushr => let (k, x, _, y) ← integral ">>>" a b; pure (Num.ofInt k (Int'.ushr k x y))
  | .bitAnd | .bitOr | .bitXor =>
    match a, b with
    | .bool x, .bool y =>
      pure (.bool (match op with | .bitAnd => x && y | .bitOr => x || y | _ => x != y))
    | _, _ =>
      let (k, x, k', y) ← integral "bitwise operator" a b
      let kk := k.join k'
      let f := match op with
        | .bitAnd => Int'.bitAnd | .bitOr => Int'.bitOr | _ => Int'.bitXor
      pure (Num.ofInt kk (f kk x y))
  | .eq => pure (.bool (valueEq a b))
  | .ne => pure (.bool (!valueEq a b))
  | .lt => pure (.bool ((← compare a b) == some .lt))
  | .le => pure (.bool (match ← compare a b with | some .lt | some .eq => true | _ => false))
  | .gt => pure (.bool ((← compare a b) == some .gt))
  | .ge => pure (.bool (match ← compare a b with | some .gt | some .eq => true | _ => false))

/-- The prefix operators. -/
def unOp (op : UnOp) (a : Value) : OpResult :=
  match op, a with
  | .not, v => .ok (.bool (!v.truthy))
  | .neg, .int i => .ok (.int (Int'.neg .i32 i))
  | .neg, .long i => .ok (.long (Int'.neg .i64 i))
  | .neg, .double f => .ok (.double (-f))
  | .bitNot, .int i => .ok (.int (Int'.bitNot .i32 i))
  | .bitNot, .long i => .ok (.long (Int'.bitNot .i64 i))
  | .neg, v => stuck s!"Not a number: -{v.typeName}"
  | .bitNot, v => stuck s!"Not an integer: ~{v.typeName}"

end BabbleFormal.Core
