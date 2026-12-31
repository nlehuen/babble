# `babblebabble`: Self-Hosted Pure-Babble Interpreter (`examples/babblebabble`)

`babblebabble` is a complete Babble interpreter written in **100% portable pure Babble** ([`BIP035`](../../docs/design/04-implemented/bip035_babblebabble.md), `BIP035-I1`–`I6`) and packaged as a standalone Maven project dogfooding `org.babblelang:babble-maven-plugin` ([`BIP055`](../../docs/design/04-implemented/bip055_multi-module-maven-and-babble-plugin.md)).

Its 16 core modules, and the `babble-syntax` lexer, parser and type checker they import, have **zero `java.*` imports**, pass `WasmPortabilityChecker` (`WASM_BARE`-clean), dogfood `std/text`, and run unmodified on both the JVM (pre-compiled at `-O2` to bytecode) and WebAssembly 3.0 (`WasmGC`) directly in the browser or Node.js.

## Architecture

```mermaid
flowchart LR
    Core["src/main/babble/babblebabble/<br/>16 pure-Babble core modules (WASM_BARE)<br/>scopes, values, env, eval, session, api"]
    PlayCore["src/main/babble/playground/<br/>playground-core.wasm (WASM_BARE, instance.babble)<br/>workspace VFS, PKZIP, permalinks, console & explain"]
    JVMBridge["jvm_bridge.ba + org.babblelang.babblebabble<br/>SelfHostedEngineBackend SPI (Launcher.open)"]
    JVMCli["jvm_cli.ba<br/>Standalone CLI JAR (babble:package-jar)"]
    WasmPlay["wasm_playground.ba + playground.html<br/>axiom wasm.playground.* (babble:compile-wasm)"]
    WasmRt["wasm_raytracer.ba<br/>axiom wasm.raytracer.*"]
    RtWasm["raytracer.wasm<br/>examples/raytracer/raytracer_link.ba"]
    WasmDoom["wasm_doom.ba<br/>axiom wasm.doom.*"]
    DoomWasm["doom.wasm<br/>examples/doom/doom_wasm.ba"]

    JVMBridge --> Core
    JVMCli --> Core
    WasmPlay --> Core
    WasmPlay -. "UI & VFS state" .-> PlayCore
    WasmPlay --> WasmRt
    WasmRt -- "Wasm-to-Wasm imports" --> RtWasm
    WasmPlay --> WasmDoom
    WasmDoom -- "Host worker link (35 Hz)" --> DoomWasm
```

### Layers

- **Portable core (`src/main/babble/babblebabble/`, 16 modules, `WASM_BARE`-clean)**:
  - **Scopes**: `scopes.ba`.
  - **Evaluation & sessions**: `values.ba`, `env.ba`, `operators.ba`, `ranges_strings.ba`, `collections.ba`, `objects.ba`, `byte_binary.ba`, `slice_ops.ba`, `flagset_ops.ba`, `builtins.ba`, `match_eval.ba`, `class_eval.ba`, `eval.ba`, `session.ba`, `api.ba`.
  - **Imported from `babble-syntax`**: the lexer, string decoder, and LL(1)/LL(2) recursive-descent + Pratt parser of [`docs/GRAMMAR.md`](../../docs/GRAMMAR.md) with its AST and diagnostics (`babble/syntax/`), and the static type and hygiene checker (`babble/types/`).
- **Pure-Babble playground core (`src/main/babble/playground/`, 5 modules, `WASM_BARE`-clean, [`BIP104`](../../docs/design/04-implemented/bip104_wasm-js-exports-stdlib-codecs-and-babble-playground-core.md))**:
  - `zip.ba` (PKZIP `STORE` builder and CRC-32-verifying reader over `std/binary` & `std/hash`), `share.ba` (virtual path hygiene, comment/raw-string-aware lexical `import("...")` scanner, RFC 3986 URI codec, `#example`/`#code`/`#ws` permalink manifests), `console_explain.ba` (rolling 256 KB `ConsoleBuffer`, diagnostic `[E####]` & `file.ba:line:col` segment tokenizer, `--explain` Markdown parser), `workspace_state.ba` (`WorkspaceController`), and `wasm_core.ba` (`export def` `instance.babble.*` entry point compiled to `playground-core.wasm` and verified across `interpret`, `O2`, and `wasm-O2` by `src/test/babble/playground/playground_core_test.ba`).
- **Thin host adapters**:
  - **JVM engine SPI**: `jvm_bridge.ba` + `src/main/java/org/babblelang/babblebabble/` (`BabbleBabbleEngineBackend`, `BabbleBabbleHost`, `BabbleBabbleScript`, `BabbleBabbleSession`) registering `org.babblelang.engine.SelfHostedEngineBackend` via `META-INF/services`.
  - **Standalone JVM CLI**: `jvm_cli.ba` packaged into an executable JAR (`target/babblebabble-cli.jar`).
  - **Browser & Node.js WebAssembly 3.0 playground**: `wasm_playground.ba` (`axiom wasm.playground.*`, including structured JSON diagnostics via `writeDiagnosticsJson`) + `playground-core.wasm` + thin strict-CSP browser host shell (`playground.html`, `playground.css`, `playground.js`, `playground-io.js`, `lsp-client.js`, `playground-worker.js`), plus `wasm_raytracer.ba` (`axiom wasm.raytracer.*`) and [`guest/raytracer.ba`](guest/raytracer.ba) linking all seven shared scenes from [`examples/raytracer/scenes/`](../raytracer/scenes/), and `wasm_doom.ba` (`axiom wasm.doom.*`) + [`guest/doom.ba`](guest/doom.ba) launching [`examples/doom/`](../doom/README.md) (`doom.wasm`).

## Prerequisites

- **JDK 25+** and **Maven 3.9+**
- **Node.js 24+** (only needed to run the WebAssembly test in `mvn test`, not for the browser playground)
- A browser with **WebAssembly 3.0** support (`WasmGC` + `try_table`/`exnref`: Chrome/Edge 119+, Firefox 120+, Safari 18.2+)

## Building

First install Babble's reactor modules (including `babble-runtime`, `babble-core`, `babble-cli`, and `babble-maven-plugin`) into your local Maven repository from the repository root:

```bash
mvn -B install -DskipTests
```

Then build `examples/babblebabble`:

```bash
# Fast build (skips the self-hosting/parity JUnit tests)
mvn -B -f examples/babblebabble/pom.xml package -DskipTests

# Full build + pure-Babble std/test suite + all JUnit unit tests & packaged/headless-Chrome playground integration tests
# (portability, parse parity with the Java parser, portable .batest.md parity, M2 raytracer scene.ppm
# parity, M3 Level-2 meta-circular self-hosting, and M5 Wasm playground + CSP browser gate)
mvn -B -f examples/babblebabble/pom.xml verify
```

This produces:

- `examples/babblebabble/target/babblebabble-1.0-SNAPSHOT.jar`: pre-compiled `-O2` classes, `.ba` sources, and `SelfHostedEngineBackend` SPI provider.
- `examples/babblebabble/target/babblebabble-cli.jar`: standalone executable CLI JAR (`java -jar`).
- `examples/babblebabble/target/playground-core.wasm` and `examples/babblebabble/target/playground-core.mjs`: pure-Babble main-thread workspace VFS, PKZIP, permalink, rolling console, and `--explain` Markdown core compiled at `-O2` (`instance.babble.*`, [`BIP104`](../../docs/design/04-implemented/bip104_wasm-js-exports-stdlib-codecs-and-babble-playground-core.md)).
- `examples/babblebabble/target/babblebabble-playground.wasm` and `examples/babblebabble/target/babblebabble-playground.mjs`: WebAssembly 3.0 playground interpreter module and ES module loader compiled at `-O2`.
- `examples/babblebabble/target/raytracer.wasm` and `examples/babblebabble/target/raytracer.mjs`: the ray tracer the playground's raytracer demo links to, compiled at `-O2` from [`examples/raytracer/raytracer_link.ba`](../raytracer/raytracer_link.ba).
- `examples/babblebabble/target/doom.wasm` and `examples/babblebabble/target/doom.mjs`: the pure-Babble Doom Episode 1 engine the playground's Doom preset launches, compiled at `-O2` from [`examples/doom/doom_wasm.ba`](../doom/doom_wasm.ba).
- `examples/babblebabble/target/scenes/*.ba`: copies of the seven shared pure-Babble scene definitions from [`examples/raytracer/scenes/`](../raytracer/scenes/) served by `-dev-server -d examples/babblebabble`.

To also run the exhaustive portable `.batest.md` parity suite:

```bash
mvn -B -f examples/babblebabble/pom.xml test -Pfull-parity
```

## Starting the Browser Playground

The browser playground (`playground.html`, `playground.css`, `playground.js`, `playground-io.js`, `lsp-client.js`, `playground-worker.js`) runs pure-Babble `playground-core.wasm` synchronously on the UI thread alongside `babblebabble` and `babble-lsp` compiled to WebAssembly 3.0 (`WasmGC`) inside dedicated Web Workers, with zero backend server and no inline scripts or styles (strict CSP compatible):

- **Top header bar**: **Share** generates zero-server URL fragment permalinks (`#example=<path>` for unmodified presets, deflate-compressed `#code=<base64url>` for single scripts, or transitive `#ws=<base64url>` for multi-file virtual workspaces resolved via `babble-lsp.wasm`'s AST-backed `babble/collectImports` with `playground-core.wasm` fallback, auto-imported safely into `/workspace` without duplicate files on reload), alongside a direct link to the [`nlehuen/babble`](https://github.com/nlehuen/babble) GitHub repository.
- **Left column (`1/6` default width, collapsible & resizable)**: `/workspace` virtual filesystem tree backed by IndexedDB (`babble-playground-workspace-v1`). Built-in presets live under `/workspace/examples/*.ba` (`weekend_cover.ba`, ..., `doom_launcher.ba`, and the language tour `hello.ba`, `bounded_ints.ba`, `sealed_match.ba`, `enums.ba`, `generics.ba`, `ownership.ba`, `bitwise.ba`, `exceptions.ba`, `life.ba`), **+ New** creates custom virtual `.ba` files, **Import** (or dragging `.ba` files onto `/workspace`) imports local scripts, **Export `.zip`** packages custom and modified `.ba` files into a zero-dependency `.zip` archive built in pure Babble (`playground/zip.ba`), per-file icons support one-click Download / Fork / Reset (plus **Reset All** when multiple presets are modified), and collapsible read-only **`system/`** (`raytracer.ba`, `doom.ba`) and **`std/`** sections let you browse or fork linked guest facades and portable Babble standard library modules.
- **Middle column (`1/3` default width, resizable & maximizable)**: single-row action toolbar (**Run (`Ctrl+Enter`)**, **Stop**, **Format (`Shift+Alt+F`)**, default-on **Types** inlay-hint toggle, confirmation-gated per-example **Reset**, **Load .WAD...** for Doom, and **Maximize**) above a read-only preview banner (with **`← Back`** and **Fork** when inspecting `system/*` or `std/*`) and the full-height CodeMirror 6 editor powered by `babble-lsp.wasm` (live diagnostics including `W0001`–`W0023` warnings, one-click Quick Fixes & `Explain E####` actions, cross-file `Ctrl/Cmd+Click` & `F12` Go-to-Definition into `/workspace/*`, `system/*`, and `std/*`, hover docs, completions, live `(` / `,` Signature Help, and inferred type inlay hints). Drag the vertical splitters between columns to resize them (double-click a splitter to restore `1/6 : 1/3 : 1/2`).
- **Right column (`1/2` default width, resizable & maximizable)**: live-streaming rolling 256 KB **Console** on top (streaming `print`/`println` every ~32 ms so partial output survives **Stop**, reporting real `/workspace/...` paths and amber warnings, linkifying `file.ba:line:col` spans to jump the editor and `[E####]`/`[W####]` codes to open the sibling **`[Explain E#### ×]`** reference tab with **Copy** and **Open in Scratch** code actions) and conditional **Screen** framebuffer (`<canvas>`) below (with **Save PNG**, **Full screen**, and **Maximize**), separated by a horizontal drag splitter to resize console vs. screen height (hidden on console-only scripts so the console fills the right column).

### Option 1: Using the Maven build (recommended)

1. Build the playground WebAssembly bundle (if you haven't already):

   ```bash
   mvn -B -f examples/babblebabble/pom.xml package -DskipTests
   ```
2. Start Babble's static dev server (which serves `.html`, `.css`, `.js`, `.mjs`, and `.wasm` with the proper MIME types and `Cache-Control: no-cache`) from the repository root:

   ```bash
   java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/babblebabble -p 8000
   ```
3. Open [http://127.0.0.1:8000/playground.html](http://127.0.0.1:8000/playground.html) in your browser, pick an example under `/workspace/examples/` or create a new virtual file in `/workspace/`, and press **Run** (`Ctrl+Enter` / `Cmd+Enter`) or **Stop** to cancel a running script.

`playground.js` automatically loads `./playground-core.{mjs,wasm}` (falling back to `./target/playground-core.*`), `./babblebabble.mjs` and `./babblebabble.wasm` (falling back to `./target/babblebabble-playground.*` when launched from the repo), then `./raytracer.{mjs,wasm}` (falling back to `./target/raytracer.*`) and `./doom.{mjs,wasm}` (falling back to `./target/doom.*`).

### Raytracer demo: an interpreted scene linked to a compiled ray tracer

The **Raytracer** presets (`weekend_cover.ba`, `three_spheres.ba`, `triceratops.ba`, `cornell_box.ba`, `sdf_cube.ba`, `sdf_sculpture.ba`, and `fractal_terrain.ba`, shared directly from [`examples/raytracer/scenes/`](../raytracer/scenes/)) are pure scene descriptions that babblebabble interprets. They `import("raytracer.ba")`, the guest module [`guest/raytracer.ba`](guest/raytracer.ba), whose pure constructors (`Sphere`, `Triangle`, `Lambertian`, `SdfSmoothUnion`, `FrillShieldSdf`, `ToonFaceMaterialField`, `Camera`, `Scene`, ...) build the scene graph and whose `render(...)` lowers it into `axiom wasm.raytracer.*` calls. Those calls run the pure-Babble ray tracer, compiled separately to `raytracer.wasm` from [`examples/raytracer/raytracer_link.ba`](../raytracer/raytracer_link.ba), which keeps every material, material field, coordinate frame, shape and distance field in handle tables and streams rendered rows to the page's `<canvas>`:

```mermaid
flowchart LR
    Scene["guest scene (editor)<br/>interpreted by babblebabble"]
    Facade["guest/raytracer.ba<br/>interpreted"]
    Adapter["wasm_raytracer.ba<br/>in babblebabble.wasm"]
    Rt["raytracer.wasm<br/>compiled ray tracer"]
    Canvas["canvas"]

    Scene -- "import" --> Facade
    Facade -- "wasm.raytracer.sphere(...)" --> Adapter
    Adapter -- "Wasm-to-Wasm call" --> Rt
    Rt -- "wasm.image.* rows" --> Canvas
```

- **Linking**: `raytracer_link.ba`'s scalar `export def` functions are WebAssembly exports ([`BIP025`](../../docs/design/04-implemented/bip025_compile-to-wasm.md) §6.2), and `playground-worker.js` passes them as babblebabble.wasm's `raytracer` imports, so each guest call goes from one Wasm module to the other without JavaScript in between. A fresh `raytracer.wasm` instance is linked for each run.
- **The `wasm` global**: babblebabble ignores `axiom` declarations, so `wasm_playground.ba` binds a `wasm` namespace in the session (`Session.defineGlobal`) whose `wasm.raytracer.*` members call the imports. The same guest files also compile with `babblec -target wasm-js` and link to the same exports, which `BabbleBabbleWasmTestCase` uses to check that the interpreted and compiled scene render identical pixels.
- **Orbiting, panning, and zooming**: once a scene has rendered, drag the image to orbit around its target, `Shift+drag` to translate the camera and target parallel to the view plane, scroll with the mouse wheel to zoom in or out (one sample per pixel while interacting; adaptive sampling up to the scene's `samples` once you release or stop scrolling), and double-click to reset the view. The run's `raytracer.wasm` instance keeps the world, so camera navigation only calls its `orbit`, `pan`, `zoom`, `resetView`, and `rerender` exports without interpreting the scene again.

### Doom demo: a minimal interpreted Babble launcher driving compiled `doom.wasm`

The **Doom** preset interprets a ~20-line user-editable Babble script that imports [`guest/doom.ba`](guest/doom.ba) and calls `doom.launch(wad: "freedoom1.wad", episode: 1, mission: 1, skill: doom.Skill.HURT_ME_PLENTY, width: 320, height: 200, ...)`. Those calls pass through `wasm_doom.ba` (`axiom wasm.doom.*`) to `playground-worker.js`, which instantiates the separately compiled `doom.wasm` ([`examples/doom/`](../doom/README.md)) and runs the live 35 Hz simulation, BSP software renderer, DMX PCM Web Audio SFX, keyboard + Pointer Lock controls, and `localStorage` quicksave/quickload slots. Click **Load .WAD...** or drop a Doom 1 IWAD (`freedoom1.wad`, `DOOM1.WAD`, `DOOM.WAD`) onto the canvas if `freedoom1.wad` is not already hosted locally (run `./examples/doom/fetch_wad.sh` to fetch Freedoom Phase 1).

### Option 2: Compiling directly with `babble-cli`

If you prefer invoking `babble-cli` directly without running `examples/babblebabble/pom.xml`:

```bash
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -compile -O2 -target wasm-js \
    examples/babblebabble/src/main/babble/babblebabble/wasm_playground.ba \
    -o examples/babblebabble/babblebabble.wasm

java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/babblebabble -p 8000
```

Then open [http://127.0.0.1:8000/playground.html](http://127.0.0.1:8000/playground.html).

## Running on the JVM

### Standalone CLI JAR

Run pure-Babble scripts (with relative `.ba` imports, no Babble compiler or `std/` bundle required) using the standalone JAR produced by `babble:package-jar`:

```bash
java -jar examples/babblebabble/target/babblebabble-cli.jar path/to/script.ba [args...]
```

### As a `BabbleScriptEngine` backend (`-Dbabble.mode=babblebabble`)

Add `babblebabble-1.0-SNAPSHOT.jar` to the classpath alongside `babble-cli` to enable `-Dbabble.mode=babblebabble` via `ServiceLoader` (including full portable `std/...` module resolution):

```bash
# Run the raytracer self-test under babblebabble
java -Dbabble.mode=babblebabble \
    -cp "examples/babblebabble/target/babblebabble-1.0-SNAPSHOT.jar:babble-cli/target/babble-cli-1.0-SNAPSHOT.jar:babble-cli/target/lib/*" \
    org.babblelang.Main examples/raytracer/selftest.ba

# Render the raytracer PPM scene byte-identically under babblebabble
java -Dbabble.mode=babblebabble \
    -cp "examples/babblebabble/target/babblebabble-1.0-SNAPSHOT.jar:babble-cli/target/babble-cli-1.0-SNAPSHOT.jar:babble-cli/target/lib/*" \
    org.babblelang.Main examples/raytracer/raytracer_ppm.ba > scene.ppm
```
