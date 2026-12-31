# BIP110: Units of Measure and Dimensional Analysis

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
|-------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 110                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                            |
| **Date**          | 2026-12-31                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| **Status**        | Draft (`BIP110-D9` and `BIP110-D14` settled; `BIP110-D1`–`D8` and `BIP110-D10`–`D13` proposed; `BIP110-Q3`–`Q7` open; `BIP110-P1`–`P6` planned)                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Depends on**    | Core scalars ([bip011_core-types.md](../04-implemented/bip011_core-types.md)), type aliases ([bip023_type-aliases.md](../04-implemented/bip023_type-aliases.md)), `dim` parameters and dimension expressions ([bip033_tensors.md](../04-implemented/bip033_tensors.md), [bip079_existential-dim-packing-for-records.md](../04-implemented/bip079_existential-dim-packing-for-records.md)), scalar bounds ([bip047_scalar-bounds.md](../04-implemented/bip047_scalar-bounds.md)), standard library ([bip051_standard-library.md](../04-implemented/bip051_standard-library.md)) |
| **Scope**         | Numbers whose static type carries a unit (`double of m`, `long of eur_cent`), declared dimensions and units, generic code over units, exact conversions, and `std/units`. The first application is a dimensionally safe `examples/raytracer`: lengths, angles, light and color.                                                                                                                                                                                                                                                                                                |
| **Compatibility** | Additive for programs that use no unit. `unit` and `dimension` become reserved words, still usable as member names. Units are erased, so generated code does not change.                                                                                                                                                                                                                                                                                                                                                                                                       |

---

## 1. Summary

A unit becomes part of a number's type. The compiler checks it, then erases it.

```babble
def u = import("std/units")

def distance = 100.0 * u.m                         # double of (u.m)
def time = 9.58 * u.s                              # double of (u.s)
def speed = distance / time                        # double of (u.m / u.s)

distance + time                                    # error: metres plus seconds
distance + 3.0 * u.ft                              # error: metres plus feet, convert first
distance + (3.0 * u.ft).to(u.m)                    # fine
def inKmh = speed.to(u.km / u.h)                   # double of (u.km / u.h)
println(speed.value(u.km / u.h), " km/h")          # a plain number, 37.578...

def price = 1999L * u.eur_cent                     # long of (u.eur_cent)
def rate = 1.08 * u.USD / u.EUR                    # double of (u.USD / u.EUR)
def dollars = price * rate                         # double of (u.usd_cent)
```

The new syntax in this document is a proposal: no compiler accepts it yet.

## 2. Motivation

### 2.1 What a `double` hides in the ray tracer

`examples/raytracer/core` has 717 `double` and 270 `Vec3` annotations. They stand for lengths, areas, ray parameters, angles in degrees, angles in radians, cosines, probabilities and tolerances, and any of them can be passed for any other. Checking the main formulas by hand and with a small prototype of §4's algebra found two real mistakes:

**The self-intersection tolerance is not a distance.** `camera.ba:140` calls `world.hit(r, 0.001, math.INFINITY)`. The bound `tmin` is compared with the ray parameter `t`, whose unit depends on the ray:

|           Ray           |                        Direction                         | Unit of `t` |             What `0.001` means              |
|-------------------------|----------------------------------------------------------|-------------|---------------------------------------------|
| Camera ray (`getRay`)   | `pixelSample - rayOrigin`, a length of about `focusDist` | none        | About 0.01 at the default `focusDist` of 10 |
| Shadow ray (`traceRay`) | Unit vector                                              | length      | 0.001                                       |
| `Lambertian` bounce     | Normal plus a random unit vector, of length 0 to 2       | length      | 0 to 0.002                                  |

This is visible. With a sphere 0.005 in front of the ray's origin and `tmin` at `0.001`, `Sphere.hit` finds the near surface when the direction has length 1. For the same ray with a direction of length 10 it skips the near surface and returns the far side, at a distance of 2.005.

**A tolerance adds a length to an area.** `raymarched_sdf.ba:92` and its copy in the main loop compute `math.max(this.hitEps, this.hitEps * s * 0.25)`. Both `hitEps` and `s` are lengths, so the second operand is an area. The formula means "grow the tolerance beyond 4 units of distance", but the 4 is hidden, and the result changes if a scene is rescaled.

### 2.2 Why a library is not enough

- **Records per quantity** (`Meters`, `Seconds`) catch wrong arguments, but every product needs its own operator: `Meters / Seconds`, `Meters * Meters`, and so on without end. `std/time`'s `Duration` works because time is rarely multiplied by anything else.
- **Encoding exponents in `dim` parameters** (`Q of (L: dim, T: dim)`) does not work today. `L + L2` in a method's return type is not inferred at the call (`E0206`), and tensor dimensions cannot be negative, so `1 / s` has no encoding. `BIP033`'s dimensions are sizes with addition and floor division. Units need a multiplicative group with inverses.

### 2.3 Goals and non-goals

Goals: reject every addition, comparison, assignment and call that mixes units; let generic code such as `Vec3` keep units through products and square roots; make conversions explicit and correct; cost nothing at run time.

Non-goals:

- **Distinguishing quantities with the same unit.** Torque and energy are both `kg * m * m / (s * s)`. Wrap one in a `record` when that matters.
- **Offset scales.** Degrees Celsius and calendar dates are points, not amounts. They stay `record`s, as `Instant` is today; `BIP110-D4` shows one for Celsius.
- **Units on tensors** and `std/autograd`. A tensor keeps a plain element type.
- **Units chosen at run time.** A currency code read from a file cannot become a type. That needs a record holding an amount and a currency.

## 3. Other Languages

|                                                                                                                                                                                                                                                                   |            What the type holds            |          Conversion           |   Run-time cost    |                                                   Lesson for Babble                                                   |
|-------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------|-------------------------------|--------------------|-----------------------------------------------------------------------------------------------------------------------|
| **F#** ([Kennedy](https://learn.microsoft.com/en-us/archive/blogs/andrewkennedy/units-of-measure-in-f-part-one-introducing-units), [generic units](https://learn.microsoft.com/en-us/archive/blogs/andrewkennedy/units-of-measure-in-f-part-three-generic-units)) | A unit                                    | Factors written by hand       | None, erased       | The closest model. A zero needs `0.0<_>` to fit any unit, and conversion factors are not checked.                     |
| **Rust [`uom`](https://docs.rs/uom)**                                                                                                                                                                                                                             | A quantity, stored in its base unit       | Automatic on input and output | None on arithmetic | Values are normalized to the base unit, which changes rounding and does not suit integer cents.                       |
| **C++ [`mp-units`](https://mpusz.github.io/mp-units/HEAD/users_guide/systems/strong_angular_system)** ([P3045](https://wg21.link/P3045/status), proposed for C++29)                                                                                               | A quantity kind and a unit                | Implicit when lossless        | None               | Separates torque from energy, at the price of a large type hierarchy. Offers angles as a real dimension as an option. |
| **[Gator](https://www.cs.cornell.edu/~asampson/blog/gator.html)** (shaders)                                                                                                                                                                                       | A reference frame and a coordinate scheme | Explicit transforms           | None               | Catches mixed coordinate systems, which units do not. See `BIP110-Q7`.                                                |

Babble follows F#: the unit is the type. It adds two things F# lacks, declared dimensions and exact conversion factors.

## 4. Proposed Design

### 4.1 `BIP110-D1`: dimensions and units are declared with `def`

```babble
export def Length = dimension                      # a base dimension
export def Time = dimension
export def Speed = dimension Length / Time         # a derived dimension

export def m = unit of Length                      # a base unit
export def s = unit of Time
export def km = unit 1000 * m                      # a scaled unit
export def ft = unit 0.3048 * m
export def h = unit 3600 * s
export def N = unit kg * m / (s * s)               # a derived unit
```

As for `type` (`BIP023-D1`), the `def` brings `export`, scoping and module access with it. The factor of a scaled unit is an exact decimal, a fraction such as `5 / 18`, or a multiple of the word `pi`. It is never a `double`.

`unit` and `dimension` are reserved words that remain valid after `.` and as member names, so `v.unit()` keeps working. Reserving them costs two renamed variables in `babble-tests`; `dimension` is not used as a name in any `.ba` or `.batest.md` file.

### 4.2 `BIP110-D2`: a numeric type takes a unit with `of`

`double of m`, `long of eur_cent`, `float of (W / (m * m * sr))`, `int(0..100) of percent`, `double? of m`. All eight numeric scalars accept one: `byte`, `short`, `int`, `long`, `float16`, `bfloat16`, `float`, `double`, and bounded forms of the integral ones.

The type grammar already parses this: `double of (m / s)` fails today with `E0204` (wrong number of type arguments), not with a syntax error. Unit expressions use `*`, `/`, names, parentheses and `1`. There is no power operator, because `^` is exclusive or in Babble. Write `m * m`, or name it: `def m2 = unit m * m`.

`double of 1` is `double`.

### 4.3 `BIP110-D3`: two units are equal when their normal forms are equal

The normal form is an exact rational factor, a power of `pi`, and an integer exponent for each base unit. Unit names are transparent, as type aliases are:

- `N * m` and `kg * m * m / (s * s)` are the same unit.
- `usd_cent / eur_cent` is `USD / EUR`, since the factors cancel.
- `km` and `m` have the same dimension but are different units.
- `km / m` is the factor 1000 with no dimension. It is not `1`, so it must be converted before it is used as a plain number.

Diagnostics print units with the names the program used, and add the normal form when the names alone do not explain the error.

### 4.4 `BIP110-D4`: arithmetic

|                      Expression                      |                         Rule                          |
|------------------------------------------------------|-------------------------------------------------------|
| `a + b`, `a - b`, `a % b`, comparisons, `==`, ranges | Same unit on both sides; `+`, `-` and `%` keep it     |
| `a * b`                                              | Units multiply                                        |
| `a / b`, `a // b`                                    | Units divide                                          |
| `-a`                                                 | Keeps the unit                                        |
| `a += b`, `a -= b`                                   | As `+` and `-`                                        |
| `a *= k`, `a /= k`                                   | `k` must have no unit, since `a`'s type cannot change |
| Bitwise operators and shifts                         | No unit allowed                                       |

Widening keeps the unit: `int of m` converts to `long of m` and `double of m`. So do the conversion functions: `float(x)` of a `double of m` is a `float of m`. A number without a unit never converts to one with a unit, nor the reverse. Overflow, rounding and the bounds of `BIP047` behave as without units.

**A literal zero has every unit.** `x > 0.0`, `math.max(0.0, x)` and `var total: double of m = 0.0` are accepted, because zero metres is zero feet. This holds for the literals only, not for constants or computed values.

The rule is safe because a unit is always a pure ratio (`BIP110-D1`), so all units of a dimension share the same zero. Temperature scales do not: 0 °C is 273.15 K. That is why degrees Celsius and Fahrenheit cannot be declared as units, and `K` is the temperature unit of `std/units`. A temperature in Celsius is a point on a scale, like a date, so it is a `record`:

```babble
export def Celsius = record (degrees: double) (
    def kelvin = fn (): double of K -> ((this.degrees + 273.15) * K)
    def minus = fn (o: Celsius): double of K -> ((this.degrees - o.degrees) * K)
    def plus = fn (d: double of K): Celsius -> (Celsius(this.degrees + d.value(K)))
) static (
    def of = fn (t: double of K): Celsius -> (this(t.value(K) - 273.15))
)

Celsius(25.0) - Celsius(20.0)                      # 5.0, a double of K
Celsius(20.0) + 5.0 * K                            # Celsius(25.0)
Celsius(20.0) + Celsius(20.0)                      # error: a sum of two points has no meaning
def t: Celsius = 0.0                               # error: a literal zero is not a Celsius
```

### 4.5 `BIP110-D5`: a unit's name is also a value

In an expression, a unit stands for one of itself, so attaching a unit is a multiplication and removing it is a division:

```babble
def d = 5.0 * m                                    # double of m
def n = 5L * eur_cent                              # long of eur_cent
def raw: double = d / m                            # 5.0
```

The unit takes the numeric type of the other operand. Multiplying or dividing by it is exact and is removed at compile time. A unit parameter `U` can be used in the same way, which gives generic code a visible way to make a constant: `math.INFINITY * U`. Apart from the argument of `to` and `value` (`BIP110-D7`), a unit cannot be used alone as a value, so `def m = u.m` always declares a unit.

### 4.6 `BIP110-D6`: generic code takes `unit` parameters

`unit` is a kind of type parameter, like `dim`. A dimension name restricts it:

```babble
def square of (U: unit) = fn (x: double of U): double of (U * U) -> (x * x)
def slower of (U: Speed) = fn (a: double of U, b: double of U): double of U -> (math.min(a, b))
```

Records, classes, interfaces and aliases take them too:

```babble
export def Vec3 of (U: unit) = record (x: double of U, y: double of U, z: double of U) (
    def plus = fn (v: Vec3 of U): Vec3 of U -> (
        Vec3(this.x + v.x, this.y + v.y, this.z + v.z)
    )
    def times of (V: unit) = fn (k: double of V): Vec3 of (U * V) -> (
        Vec3(this.x * k, this.y * k, this.z * k)
    )
    def dot of (V: unit) = fn (v: Vec3 of V): double of (U * V) -> (
        this.x * v.x + this.y * v.y + this.z * v.z
    )
    def length = fn (): double of U -> (math.sqrt(this.dot(this)))
    def unit = fn (): Vec3 of 1 -> (this / this.length())
)
```

The fields stay unboxed `double`s, because `U` only occurs inside `double of U`.

A call solves its unit parameters from the arguments, as calls do for types. Parameters that occur alone are solved first. What remains must have the form "a power of one parameter equals a known unit": `sqrt` takes a `double of (U * U)`, so an area gives a length. If an exponent is not divisible or the factor is not a perfect square, the call is an error: `math.sqrt(distance)` where `math.sqrt(distanceSquared)` was meant is rejected at the call.

As for types, a function is generic over units only when it says so.

### 4.7 `BIP110-D7`: conversions are explicit and exact

Two methods convert to another unit of the same dimension. They differ in whether the result keeps the unit:

|     Call      | Result for `x: double of m`  |                            Use                            |
|---------------|------------------------------|-----------------------------------------------------------|
| `x.to(ft)`    | `double of ft`               | Keep computing with units                                 |
| `x.value(ft)` | `double`, the number of feet | Print, store, or pass to Java or a function without units |

`x.value(ft)` equals `x.to(ft) / ft`. It names the unit where the unit is dropped, so a reader never has to guess what the plain number means.

The argument is a unit (`BIP110-D5`), so `speed.value(km / h)` needs no other syntax. It is read at compile time: a computed number is an error. An earlier draft wrote `x.to of ft ()`, which reads badly.

- **Floating point:** the compiler computes the ratio exactly. It multiplies by the ratio or divides by its inverse if one of them is exactly representable, and otherwise multiplies by the nearest representable value. All engines give the same bits.
- **Integers:** allowed when the ratio is a whole number, such as kilometres to metres. The other direction loses digits and is an error that suggests converting to `double` first.
- **Unit parameters:** both units must be known. A generic function cannot convert, because units do not exist at run time. The exception is `x.value(U)` on a `double of U`, which needs no ratio.
- **No fixed ratio:** see `BIP110-D8`.

Nothing converts implicitly, not even metres to millimetres.

### 4.8 `BIP110-D8`: a dimension can have several base units, as money does

```babble
export def Money = dimension
export def EUR = unit of Money
export def USD = unit of Money
export def eur_cent = unit EUR / 100
```

`EUR` and `USD` are both amounts of money, but no constant links them. So `x.to(USD)` on euros is an error that asks for a rate, and a rate is an ordinary number of type `double of (USD / EUR)`. Using a rate upside down gives `EUR * EUR / USD`, which no price accepts.

```babble
def exchange of (A: Money, B: Money) = fn (amount: long of A, rate: double of (B / A)): long of B -> (
    math.round(amount * rate)
)
```

Amounts should be whole cents in a `long`. Units do not choose a rounding rule or stop a `double` amount from drifting; see `BIP110-Q4`.

### 4.9 `BIP110-D9` (settled, from `BIP110-Q2`): angles are a dimension

`rad` is the base unit of `Angle`, `deg` is `pi / 180 * rad`, `turn` is `2 * pi * rad`, and the solid angle `sr` is `rad * rad`. The SI treats the radian as a plain number, which would let degrees and radians mix with counts and ratios. `mp-units` offers the same choice as a separate system.

`std/units` provides `sin`, `cos`, `tan`, `asin`, `acos`, `atan` and `atan2` over `rad`. The functions of `std/math` keep taking a plain `double`, so existing code is unaffected, and passing them an angle in degrees is an error.

The cost is that an arc length needs its radian removed: `radius * angle / rad`. In the ray tracer, angles almost always go straight into a trigonometric function. The rejected alternative made `rad` a name for `1` and `deg` a name for `pi / 180`. Degrees would still not pass as radians and arc lengths would need no division, but any ratio would pass as an angle, and `sr` would disappear from radiance.

### 4.10 `BIP110-D10`: units are erased

Units exist until the typed tree is lowered. `HIR`, both backends and the interpreter see plain numbers. This has the same consequences as erased type arguments:

- `x is double of m` is an error, and so is `x as double of m`. Write `(x as double) * m`.
- A value that passes through `any` or into a `string` loses its unit. `"" + 5.0 * m` is `"5.0"`; see `BIP110-Q5`.
- Two alternatives of an `overload` that differ only by unit are rejected, and a union cannot hold two units of the same numeric type.
- A Java method takes and returns plain numbers, so a unit must be divided out before the call.

### 4.11 `BIP110-D11`: `std/math` keeps units

|                                               Functions                                               |             Signature              |
|-------------------------------------------------------------------------------------------------------|------------------------------------|
| `abs`, `min`, `max`, `clamp`, `floor`, `ceil`, `round`, `trunc`, `hypot`, `copySign` (first argument) | Keep `U`                           |
| `lerp`                                                                                                | Two ends in `U`, a plain `t`       |
| `smoothstep`, `signum`, `isNaN`, `isFinite`                                                           | Take `U`, return a plain result    |
| `sqrt`, `cbrt`                                                                                        | `U * U` to `U`, `U * U * U` to `U` |
| `fma`                                                                                                 | `U`, `V`, `U * V` to `U * V`       |
| `exp`, `log`, `pow`, `sinh`, `cosh`, `tanh`                                                           | Plain numbers only                 |

The arms of each `overload` gain a `unit` parameter. Their bodies and intrinsics do not change.

### 4.12 `BIP110-D12`: `std/units`

A portable module with no run-time content beyond the angle functions:

- **Dimensions:** `Length`, `Mass`, `Time`, `Current`, `Temperature`, `Luminosity`, `Angle`, `Money`, and the usual derived ones.
- **SI:** `m`, `kg`, `s`, `A`, `K`, `cd`, `rad`, `sr`, `Hz`, `N`, `J`, `W`, `lm`, `lx`, with common multiples such as `mm`, `km`, `ms`, `ns`.
- **Others:** `inch`, `ft`, `mile`, `lb`, `lbf`, `minute`, `h`, `day`, `deg`, `turn`.
- **Money:** `EUR`, `USD`, `GBP`, `JPY`, `CHF` and their cents. A program can declare any other currency in one line.

### 4.13 `BIP110-D13`: color is a vector of channels plus a unit, and encodings are types

Units describe scale. They cannot describe a curve such as gamma, or a choice of primaries. So a color uses both tools:

- `Color of (U: unit)` holds three **linear** channels. Reflectance is `Color of 1`, and emitted light is `Color of radiance`.
- An **encoded** color, ready for a screen, is a different `record`. It has no `plus` or `times`, because arithmetic on encoded values is wrong.

## 5. First Application: `examples/raytracer`

### 5.1 The quantities

|                         Quantity                         |                Today                 |                         Proposed                         |
|----------------------------------------------------------|--------------------------------------|----------------------------------------------------------|
| Point, displacement, radius, `q`, `u`, `v`, bounding box | `Vec3`, `double`                     | `Vec3 of m`, `double of m` (one scene unit is one metre) |
| Normal, unit direction, basis vector                     | `Vec3`                               | `Vec3 of 1`, aliased as `Dir3`                           |
| `lengthSquared`, `AreaLight.area`, `Sphere.radiusSq`     | `double`                             | `double of (m * m)`                                      |
| `Quad.w` (`n / n.dot(n)`)                                | `Vec3`                               | `Vec3 of (1 / (m * m))`                                  |
| `vfov`, `defocusAngle`, `angleDeg`                       | `double`, with a comment or a suffix | `double of deg`                                          |
| `theta`, `phi`                                           | `double`                             | `double of rad`                                          |
| `SdfTwist.rate`                                          | `double`, "radians per unit Y"       | `double of (rad / m)`                                    |
| `albedo`, `attenuation`                                  | `Color`                              | `Color of 1`                                             |
| `emission`, background, `rayColor`                       | `Color`                              | `Color of radiance`                                      |
| Solid angle of a light                                   | Folded into `weight`                 | `double of sr`                                           |
| Pixel after exposure                                     | `Color`                              | `Color of 1`, then `EncodedRgb`                          |

with, in `core/`:

```babble
export def radiance = unit u.W / (u.m * u.m * u.sr)
export def Dir3 = type Vec3 of 1
```

### 5.2 `BIP110-D14` (settled, from `BIP110-Q1`): every ray has a unit direction

The two meanings of `t` in §2.1 cannot share a type, so the migration has to choose. Every ray has a direction of length 1, so that `t` is a distance everywhere:

```babble
export def Ray = record (origin: Vec3 of m, dir: Dir3) (
    def at = fn (t: double of m): Vec3 of m -> (this.origin + this.dir * t)
)

export def Hittable = interface extends Describable, Send (
    def hit: fn (r: Ray, tmin: double of m, tmax: double of m): HitRecord?
)
```

`camera.ba` then passes `0.001 * m`, and that is one millimetre for every ray. This changes the rendered images slightly, so it lands first, in its own commit, with regenerated assets. The rejected alternative is `Ray of (T: unit)` with `dir: Vec3 of (m / T)`. It keeps today's images, but `HitRecord`, `Hittable` and every shape gain a parameter, and a consistent tolerance needs a division by each ray's length.

A signature cannot prove that a `Dir3` has length 1. It only proves that nobody passed a displacement in metres. Making the constructor of a separate `Dir3` record private would prove more, at the cost of a second vector type.

### 5.3 Geometry

```babble
def hit = fn (r: Ray, tmin: double of m, tmax: double of m): HitRecord? -> (
    def oc = this.center - r.origin                # Vec3 of m
    def h = r.dir.dot(oc)                          # double of m
    def c = oc.lengthSquared() - this.radiusSq     # double of (m * m)
    def discriminant = h * h - c                   # double of (m * m)
    if discriminant < 0.0 then (return null)
    def sqrtd = math.sqrt(discriminant)            # double of m
    ...
)
```

Writing `h - c`, forgetting the square root, or comparing `discriminant` with `tmin` becomes an error. The marching tolerance of §2.1 becomes `math.max(this.hitEps, this.hitEps * (s / (4.0 * m)))`. It gives the same bits as today, and shows the hidden distance.

### 5.4 Light

A light reports what it emits and how large it looks from the surface. The material turns that into reflected light:

```babble
export def DirectSample = record (
    dir: Dir3,
    dist: double of m,
    solidAngle: double of sr,
    emission: Color of radiance,
)

def omega = cosLight * this.area / distSq * u.sr   # AreaLight: area over squared distance
def brdf = attenuation * (float(1.0 / math.PI) / u.sr)   # Lambertian: Color of (1 / sr)
direct += brdf * sample.emission * float(cosSurf * sample.solidAngle)   # Color of radiance
```

Today a single `weight` contains the cosine, the solid angle and the `1 / PI` of a Lambertian surface, so the light silently assumes the material. With the terms apart, leaving out the division by `PI * sr`, or adding `attenuation` to `emission`, is an error. Forgetting `PI` alone, or a cosine, is not: both are plain numbers. Splitting `weight` changes the order of the operations, so it may change the last bits of the image and lands with the unit directions of §5.2.

### 5.5 Color

```babble
export def Color of (U: unit) = record (r: float of U, g: float of U, b: float of U) (
    def times = overload (
        fn of (V: unit) (k: float of V): Color of (U * V) -> (...),
        fn of (V: unit) (c: Color of V): Color of (U * V) -> (...),
    )
    def expose = fn (perUnit: float of (1 / U)): Color of 1 -> (this * perUnit)
)

export def EncodedRgb = record (r: int(0..255), g: int(0..255), b: int(0..255))
export def encode = fn (c: Color of 1): EncodedRgb -> (...)
```

`encode` accepts only an exposed color, so the step from radiance to screen values has to be written. Today it is an implicit exposure of 1. Encoding twice is impossible, because `encode` does not take an `EncodedRgb`. All colors use the same primaries, so a color space parameter is left out until a second one is needed.

### 5.6 What it costs

- **Run time:** none from units. Unit directions add a square root for each camera and diffuse ray and save a division in `Sphere.hit` and a length computation in `RaymarchedSdf.hit`; the net effect must be measured.
- **Annotations:** those of `core/` change. Scenes mostly gain `* m` and `* deg` on their constants.
- **Zero values:** `Vec3.zero` and `Color.black` become calls, `Vec3.zero()`, because a `static` value of a generic record cannot infer its parameter (`E0206` today). They occur in five files of `core/` and in the Cornell box scene.
- **The playground:** `examples/babblebabble/guest/raytracer.ba` mirrors the scene API, so `babblebabble` must parse and erase units before the migration starts.

## 6. Implementation

- **Parser:** `unit` and `dimension` declarations, and `unit` as a parameter kind, in `org.babblelang.parser`, `babble-syntax` and the Lean front end. Unit arguments reuse `AstType.DimExpr`.
- **Types:** a unit field on numeric types, and a new `UnitAlgebra` next to `DimAlgebra`: exact factor (`BigInteger` ratio and power of `pi`), exponents, equality, and the matching rule of `BIP110-D6`. It shares no code with `DimAlgebra`, whose expressions have addition and floor division.
- **Checking:** `OperatorTypes`, `Coercion`, `SubtypingDerivation`, `CallSolver`, `TypeJoins`, `ValueEqualityOverlap`, `TypeDisplay` and `TypedModuleSummary`.
- **Lowering:** `TypedTree` types lose their units. `x * m` and `x / m` become `x`, and `.to` becomes one multiplication or division.
- **Risk:** the arms of `std/math` become generic while staying intrinsics. If a call no longer resolves to the same `HIR`, performance suffers everywhere. The existing `hir` and `wat` goldens must pass unchanged.

## 7. Testing

- `.batest.md` specs for each rule of §4, with one passing and one failing case, on all engines.
- Law tests of `UnitAlgebra` from Java values: the group laws, and that printing and parsing a unit gives it back.
- A `BIP032` round on erasure: units through `any`, unions, overloads, callbacks, interface methods, modules and Java calls. Accepting two different units as equal is a jailbreak.
- `hir` and `wat` goldens showing that a function on `double of m` compiles to the same code as on `double`.
- For the ray tracer: the type migration, taken after the changes of §5.2 and §5.4, must leave `scene.ppm` identical byte for byte.

## 8. Open Questions

|       ID        |                                                                                                                                                                     Question                                                                                                                                                                     |
|-----------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **`BIP110-Q3`** | **Integer or rational exponents?** Rational ones allow `sqrt` of any unit and noise densities in `V / sqrt(Hz)`. Integer ones report a wrong `sqrt` where it is written. *Leaning:* integers.                                                                                                                                                    |
| **`BIP110-Q4`** | **Does money need a decimal type?** Cents in a `long` cover prices and totals. Interest, taxes and other currencies' subunits need a rounding rule. *Leaning:* a separate BIP for a decimal type, which would then accept units like any other numeric type.                                                                                     |
| **`BIP110-Q5`** | **Should printing show the unit?** `"" + distance` could give `5.0 m`, since the unit is known at compile time, but not in generic code or through `any`. *Leaning:* print the number only, and add an explicit formatting function that requires a known unit.                                                                                  |
| **`BIP110-Q6`** | **Should `Duration` become `long of ns`?** It would work with speeds and rates, and drop a record. It is used by `std/net` and `std/time`. *Leaning:* keep the record, and add conversions to and from `std/units`.                                                                                                                              |
| **`BIP110-Q7`** | **Should points differ from displacements, and world space from object space?** `Vec3 of m` allows adding two points. A `Point3` record, or a phantom frame parameter as in Gator, would catch this and mixed frames in `transforms.ba`. *Leaning:* not in the first migration. Both are possible with records later, without a language change. |

## 9. Planned Phases

- **`BIP110-P1` (language core):** declarations, `of` on numeric types, `UnitAlgebra`, arithmetic, `unit` parameters, conversions, diagnostics with `--explain` texts, and erasure on every engine. The parsers of `babble-syntax` and `babblebabble` accept and erase units in the same change.
- **`BIP110-P2` (standard library):** `std/units`, and unit parameters in `std/math`.
- **`BIP110-P3` (self-hosted checker):** the same rules in `babble-syntax`, so that the editor and the playground report unit errors.
- **`BIP110-P4` (ray tracer):** unit directions and the split of `DirectSample.weight` with regenerated images, then the units of §5 with identical images, in `examples/raytracer` and its playground copy.
- **`BIP110-P5` (money and time):** currencies, `exchange` with explicit rounding, and conversions with `std/time`.
- **`BIP110-P6` (formal and docs):** the unit algebra and erasure in Featherweight Babble, a `BIP032` round, and the `babble-language` skill.

`BIP110-P1` and `BIP110-P2` are useful on their own. The ray tracer needs `BIP110-P1` and `BIP110-P2`.
