# Unified Babble Ray Tracer (`examples/raytracer`)

A single, layered ray tracer written maximally in **pure Babble** (math, RNG, BVH, materials, geometries, camera, and scenes) with only a **thin target-specific IO layer** bridging to the JVM or WebAssembly 3.0 (`WasmGC`).

Every scene renders **byte-for-byte identically** across `interpret`, compiled JVM (`-O0`, `-O1`, `-O2`, single-threaded or multi-threaded), ahead-of-time jars (`babblec -target jvm`), WebAssembly 3.0 on Node.js, and WebAssembly 3.0 in the browser (`<canvas>`).

## Rendered Scenes

|              Weekend Cover (`cover`, 800×450)              |               Sculpted SDF Cube (`sdf-cube`, 800×450)               |              Baby Triceratops (`triceratops`, 400×400)              |              Cornell Box (`cornell-box`, 400×400)              |
|------------------------------------------------------------|---------------------------------------------------------------------|---------------------------------------------------------------------|----------------------------------------------------------------|
| ![Weekend Cover rendered in pure Babble](assets/scene.png) | ![Sculpted SDF Cube raymarched in pure Babble](assets/sdf_cube.png) | ![Baby Triceratops rendered in pure Babble](assets/triceratops.png) | ![Cornell Box rendered in pure Babble](assets/cornell_box.png) |

|                                   Fractal Terrain (`fractal-terrain`, 800×450)                                    |
|-------------------------------------------------------------------------------------------------------------------|
| ![Fractal alpine island terrain with tail-recursive hydraulic erosion in pure Babble](assets/fractal_terrain.png) |

## Architecture

```mermaid
flowchart LR
    Core["core/<br/>100% pure Babble (WASM_BARE)<br/>std/math, std/sys, std/collections, std/func,<br/>vec3, ray, aabb, materials, geometry/, camera, scene"]
    Scenes["scenes/<br/>100% pure Babble (WASM_BARE)<br/>weekend_cover, three_spheres, triceratops,<br/>cornell_box, sdf_cube, sdf_sculpture,<br/>fractal_terrain, raytracer, registry"]
    IO_PPM["io/cli.ba + io/sink.ba + io/ppm.ba<br/>Portable std/sys + std/text + std/io PPM (JVM + Wasm)"]
    IO_JVM["io/jvm/png.ba<br/>std/time + std/sys + JVM Thread pool + BufferedImage + PNG"]
    IO_WASM["io/wasm/canvas.ba<br/>axiom wasm.canvas.*"]

    Scenes --> Core
    IO_PPM --> Core
    IO_JVM --> Core
    IO_WASM --> Core
```

### Layers

1. **`core/` — Rendering engine, materials, and geometries (`WASM_BARE`-clean)**
   - **Standard Library (`std/math`, `std/sys`, `std/collections`, `std/func`, `std/atoms`)**: Uses Babble's portable standard library directly — `std/math` (`StrictMath`/IEEE-754 on JVM, bit-exact `fdlibm` on Wasm), `std/sys.Lcg32` (deterministic 32-bit LCG with per-scanline `Lcg32.forRow(seed, y)` so single- and multi-threaded renders match bit-for-bit), `std/collections.copyOf`, `std/func.partition`, and auto-imported `Iterable`.
   - **Math & Interfaces**: `vec3.ba` (`record Vec3` with cosine-weighted `Vec3.randomCosineDirection`), `color.ba` (`record Color` with 32-bit `float` RGB channels, `Color.srgb`, `toPpm()`, `packRgb()`, and bounded `int(0..255)` display conversion helpers), `onb.ba` (orthonormal basis `Onb` around a normal, *Ray Tracing: The Rest of Your Life* ch. 7–8), `ray.ba`, flat 6-double `aabb.ba` (with unboxed `Interval` slab span), `interfaces.ba` (`Describable`, `Scatter`, `DirectSample`, `Light`, `AreaLight`, `SphereLight`, `Material`, `HitRecord`, `Hittable`, `emptyHittable`), `background.ba` (`SkyBackground`, `SolidBackground`).
   - **Core Material Library (`materials.ba`)**: Immutable `record` materials implementing `Material` — `Lambertian`, `CosineLambertian` (the same cos θ / π bounce sampled through an `Onb`), `Metal`, `Dielectric`, `Emissive`, and `Toon`.
   - **Core Geometry Library (`geometry/`)**: `Sphere` (`Sphere.fromLight`), planar `Quad` (`Quad.fromLight`), planar `Triangle`, & 6-sided `Box`, rigid-body `Translate` & `RotateY` transforms, oriented `Ellipsoid`, analytic tapered `RoundCone` (+ `addQuadraticBezierTube`), Fourier-contoured 3D `SculptedLobe`, Signed Distance Fields ([Inigo Quilez — Distance Functions](https://iquilezles.org/articles/distfunctions/), `sdf.ba`: `SdfSphere`, `SdfEllipsoid`, `SdfRoundCone`, `SdfBox`, `SdfRoundBox`, `SdfBoxFrame`, `SdfTorus`, `SdfCapsule`, `SdfCylinder`, `SdfOctahedron`, `SdfFn`; `sdf_ops.ba`: exact & C1 smooth CSG Booleans, `SdfRound`, `SdfOnion`, rigid/scale/twist transforms), sphere-tracing `RaymarchedSdf` ([Inigo Quilez — Raymarching Distance Fields](https://iquilezles.org/articles/raymarchingdf/), `raymarched_sdf.ba`, with AABB slab clipping, signed interior refraction, 4-tap [tetrahedral SDF normals](https://iquilezles.org/articles/normalsSDF/), zero-allocation per-hit `MaterialField`, and optional view-independent 3D near-miss cartoon silhouette outlining via `outlineMat` / `outlineWidth`), composable `MaterialField`s (`material_fields.ba`: `SolidMaterialField`, `TileFloorMaterialField`, `SdfThresholdMaterialField`) & 3D character primitives (`toon_character.ba`: `LocalFrame`, `FrillShieldSdf`, `Toon*MaterialField`), pure-Babble `HittableList` (`implements Hittable, Iterable of Hittable`), and pure-Babble `BVHNode` (built with the binned surface area heuristic of Wald, "On fast Construction of SAH-based Bounding Volume Hierarchies" (2007), and front-to-back traversal: each node caches its children's boxes, so a missed child costs no dispatch, and visits the nearer child first, skipping the farther one when the nearer hit lies before its box).
   - **Rendering (`camera.ba`, `scene.ba`, `core.ba`)**: Pure thin-lens `Camera` with optional direct light sampling (Next Event Estimation for both planar `AreaLight` and solid-angle `SphereLight` emitters), optional per-scanline [adaptive sampling](#5-adaptive-sampling), and `BIP017` effect-polymorphic `renderRow` (`fn calling emit`), plus `Scene` record bundling world, camera, and seed.
2. **`scenes/` — Pure scene definitions (`WASM_BARE`-clean, shared directly with the [`babblebabble` playground](../babblebabble/README.md))**
   - `raytracer.ba` (unified pure scene-description API re-exporting `core/`, mirrored by `examples/babblebabble/guest/raytracer.ba` so every scene runs unmodified in both environments)
   - `weekend_cover.ba` (*Ray Tracing in One Weekend* Ch. 14 22×22 marble cover scene)
   - `three_spheres.ba` (*Ray Tracing in One Weekend* Ch. 13 three-spheres scene)
   - `triceratops.ba` (360°-solid, turntable-proof Baby Triceratops sculpted purely from 3D Signed Distance Fields — `SdfEllipsoid`, `SdfRoundCone`, `SdfSphere`, `SdfTorus`, a curved scalloped `FrillShieldSdf`, and smooth CSG — with `Toon` cel shading, procedural 3D `Toon*MaterialField` facial/belly/crease seams, and view-independent 3D near-miss cartoon silhouette inking; 100% WebAssembly-portable!)
   - `cornell_box.ba` (*Ray Tracing: The Next Week* Ch. 8 classic Cornell Box with green/red walls, ceiling `AreaLight`, and two rotated matte `Box` instances, all `CosineLambertian`)
   - `sdf_cube.ba` (Sculpted CSG Cube Hero — sphere-traced carved rounded cube with smooth Boolean cutouts, chrome box-frame ribs, gold-inlaid cavity via `SdfThresholdMaterialField`, nested refractive glass crystal & glowing core, smooth-blended copper torus sculpture, and twisted metallic pillar on a procedural `TileFloorMaterialField` studio floor)
   - `sdf_sculpture.ba` (SDF Sculpture — smooth CSG rounded cube melting into a sphere with a bored tunnel, twisted pillar, tilted glass torus, and chrome companion sphere)
   - `fractal_terrain.ba` (Fractal alpine island terrain — idiomatic rotated multifractal FBM `ridgeFbm` and 8,000-step `BIP024` self-tail-recursive hydraulic droplet erosion `erodeDroplets` running in `O(1)` stack space across JVM and Wasm, emitting a watertight `Triangle` mesh shaded by elevation and facet slope over a reflective `Metal` lake and golden-hour spherical `SphereLight` sun)
   - `registry.ba` (`match`-based lookup by scene name)
3. **`io/` — Thin target-specific IO & execution adapters**
   - `io/cli.ba`, `io/sink.ba`, and `io/ppm.ba`: Shared `std/sys.args` + `std/text.parseInt` CLI parsing, `PixelSink` interface, sequential scanline driver, and portable buffered ASCII `P3` PPM writer (`std/io.BufferedWriter(io.stdout)` + `std/text.StringBuilder`).
   - `io/jvm/png.ba`: Thin JVM-only adapter (~65 lines) using `std/time.clock` and `std/sys.runtimeInfo().cpuCount` — the **only** module using `java.*`/`javax.*` (`Thread`, `AtomicInteger`, `BufferedImage`, `ImageIO`).
   - `io/wasm/canvas.ba`: Thin Wasm-only adapter (~20 lines) — the **only** module declaring `axiom wasm.canvas.*`.
4. **`raytracer_link.ba` — Linkable WebAssembly scene library**
   - Compiles the core to a standalone `raytracer.wasm` whose scalar `export def` functions (`lambertian`, `sphere`, `sdfSmoothUnion`, `add`, `addSphereLight`, `camera`, `render`, `orbit`, `pan`, `zoom`, `resetView`, `rerender`, ...) are WebAssembly exports over handle tables, streaming pixels through `axiom wasm.image.*`. Renders use [adaptive sampling](#5-adaptive-sampling) (±0.01, rounds of 16) with the requested sample count as the per-pixel cap, so one-sample previews stay uniform. The [`babblebabble` playground](../babblebabble/README.md#raytracer-demo-an-interpreted-scene-linked-to-a-compiled-ray-tracer) links them to an interpreted scene description and lets you drag to orbit, `Shift+drag` to pan, and scroll to zoom the camera.

## Running

Build Babble first from the repository root:

```bash
mvn package
```

### 1. Multi-threaded PNG rendering on the JVM (`raytracer_jvm.ba`)

```bash
# Weekend Cover (800x450, 20 spp, 16 threads)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba cover examples/raytracer/assets/scene.png 800 20 16

# Baby Triceratops (400x400, 16 spp, 16 threads)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba triceratops examples/raytracer/assets/triceratops.png

# Cornell Box (400x400, 256 spp, 16 threads)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba cornell-box examples/raytracer/assets/cornell_box.png 400 256 16

# Sculpted SDF Cube (800x450, 96 spp, 16 threads)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba sdf-cube examples/raytracer/assets/sdf_cube.png 800 96 16

# Fractal Terrain (800x450, 16-256 adaptive spp at ±0.008)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba fractal-terrain examples/raytracer/assets/fractal_terrain.png 800 256 16 0.008

# Score the Triceratops render against assets/triceratops.jpg
python3 examples/raytracer/assets/score_triceratops.py
```

Pass `1` as the thread count to run single-threaded (also works under `-Dbabble.mode=interpret`).

Two more optional arguments turn on [adaptive sampling](#5-adaptive-sampling): `[tolerance] [minSamples]` after the thread count, with `samples` becoming the per-pixel cap:

```bash
# Cornell Box, 16 to 1024 spp per pixel, each pixel within ±0.01 of full scale at 95% confidence
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_jvm.ba cornell-box examples/raytracer/assets/cornell_box.png 400 1024 16 0.01
```

### 2. Portable PPM output on JVM, AOT jar, or WebAssembly Node.js (`raytracer_ppm.ba`)

```bash
# Direct JVM execution (defaults to cover 400x225, 20 spp -> matches assets/scene.ppm byte-for-byte)
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_ppm.ba > scene.ppm

# Ahead-of-time standalone JVM jar
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile examples/raytracer/raytracer_ppm.ba -o raytracer.jar
java -jar raytracer.jar > scene.ppm

# Adaptive sampling: [scene] [width] [samples] [maxDepth] [gridRadius] [tolerance] [minSamples]
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/raytracer_ppm.ba cornell-box 300 512 10 11 0.01 > cornell_box.ppm

# WebAssembly 3.0 (WasmGC) on Node.js — produces the exact same PPM byte-for-byte
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-js examples/raytracer/raytracer_ppm.ba -o raytracer.wasm
node raytracer.mjs > scene.ppm
node raytracer.mjs triceratops 160 16 > triceratops.ppm
node raytracer.mjs cornell-box 300 32 > cornell_box.ppm
```

### 3. Interactive WebAssembly 3.0 browser `<canvas>` (`raytracer_wasm.ba` + `wasm_canvas.html`)

```bash
# Option 1: Maven build (outputs examples/raytracer/target/raytracer-wasm.{wasm,mjs})
mvn -B -f examples/raytracer/pom.xml package

# Option 2: Direct CLI compilation
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -target wasm-js \
    examples/raytracer/raytracer_wasm.ba \
    -o examples/raytracer/raytracer_wasm.wasm

java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/raytracer -p 8080
# Open http://127.0.0.1:8080/wasm_canvas.html and pick Cover, Three Spheres, Baby Triceratops, Cornell Box, Sculpted SDF Cube, SDF Sculpture, or Fractal Terrain
```

### 4. Fast-Iteration HTTP Render Server (`render_server.sh` + `server/RenderServer.java`)

For rapid scene-graph iteration without JVM startup or core-module recompilation overhead, compile and launch the dedicated warm-JVM render server once:

```bash
./examples/raytracer/render_server.sh --port 7332
```

Then POST a **hermetic** Babble module exporting `export def scene = fn (): Scene | Hittable | HittableList -> (...)` to `POST /render?<options>`. The server configures Babble's compiler with `allowAxioms(false)` and `allowTopLevelIO(false)`, blocks imports under `io/`, and binds `client.scene` through a typed non-`io` harness — so Babble's effect checker statically rejects any `io` (top-level, `static` block, inside `scene()`, inside returned geometry/material callbacks, dynamic `import(...)`, or `axiom` smuggling) **before a single instruction of client code executes**:

```bash
# Minimal hermetic Hittable module -> PNG
curl -sS -X POST "http://127.0.0.1:7332/render?width=240&spp=16&yaw=25&pitch=15&dist=4&bg=white" \
  --data-binary 'def core = import("core/core.ba"); export def scene = fn (): core.Hittable -> (core.Sphere(core.Vec3.zero, 1.0, core.Lambertian(core.Color(0.8f, 0.25f, 0.35f))))' \
  -o sphere.png

# Full scene file (each built-in scene exports hermetic `scene`) + perceptual reference score & diff strip
curl -sS -D - -X POST "http://127.0.0.1:7332/render?width=160&spp=32&ref=assets/triceratops.jpg&diff=true" \
  --data-binary @examples/raytracer/scenes/triceratops.ba \
  -o diff_strip.png

# Adaptive sampling: up to 256 spp per pixel, each pixel within ±0.01 (minSpp defaults to 16)
curl -sS -X POST "http://127.0.0.1:7332/render?width=240&spp=256&adaptive=0.01&minSpp=16" \
  --data-binary @examples/raytracer/scenes/cornell_box.ba \
  -o cornell_adaptive.png

# Multi-angle 6-view turntable contact sheet (reuses one BVH build)
curl -sS -X POST "http://127.0.0.1:7332/render?width=200&spp=16&turntable=front,right30,left30,top35,side90,back" \
  --data-binary @examples/raytracer/scenes/triceratops.ba \
  -o turntable.png
```

### 5. Adaptive sampling

By default every pixel takes exactly `samplesPerPixel` samples. With a `Camera` `adaptiveTolerance` above `0.0` (`registry.buildScene(adaptiveTolerance: ...)`, `Camera.withAdaptiveSampling(...)`, the `tolerance` CLI argument, or `adaptive=` on the render server), `samplesPerPixel` becomes a per-pixel cap and each scanline is sampled in rounds of `adaptiveMinSamples` (default 16) samples per pixel:

1. Each pixel tracks the per-channel sum and sum of squares of its samples.
2. After each round, a pixel's error is the 95% confidence half-width of its *displayed* value (after the gamma-2 `sqrt`, by the delta method: `1.96·σ / (2·sqrt(n·mean))`) relative to `adaptiveTolerance`, which is a fraction of full scale (`0.01` ≈ ±2.5 of 255 levels).
3. A pixel takes another round while it, **or any pixel within 2 of it on the same row**, is above tolerance and it is under the cap. A pixel whose first samples all missed a rare contribution (a dark corner lit only by indirect bounces, a pixel straddling the light's edge) reports zero variance; its noisier neighbors keep it sampling instead of leaving it black.

Flat regions (sky, backgrounds, walls) stop at `adaptiveMinSamples` while edges, soft shadows, depth of field and caustics keep sampling. Because the stopping rule only looks along the row and every row draws from its own `Lcg32.forRow(seed, y)`, adaptive renders stay byte-for-byte identical across thread counts, `interpret`, `-O0`/`-O1`/`-O2`, and WebAssembly. `Camera.rowSampleCounts(j, world, seed)` returns how many samples each pixel of a row took.

Adaptive sampling saves time, not quality: at a given tolerance it reaches about the error of the matching fixed sample count, sooner. Single runs on 32 threads, RMSE in 8-bit display space against a 4096-spp (Cornell Box) or 2048-spp (Weekend Cover) reference:

|         Scene          |      Fixed sampling       |          Adaptive sampling          |
|------------------------|---------------------------|-------------------------------------|
| Cornell Box, 200×200   | 512 spp: RMSE 1.58, 4.6 s | ±0.01, ≤ 512 spp: RMSE 1.58, 4.0 s  |
| Weekend Cover, 320×180 | 256 spp: RMSE 1.89, 0.9 s | ±0.01, ≤ 256 spp: RMSE 1.91, 0.74 s |

The Cornell Box is noisy almost everywhere, so it gains least. Scenes with sky or flat backgrounds gain more.

### 6. Pure-Babble Self-Test Suite (`selftest.ba`)

```bash
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar examples/raytracer/selftest.ba
```
