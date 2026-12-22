# BIP080: `examples/doom` — Clean-Room Pure-Babble Doom Engine on WebAssembly 3.0 & Playground

|                   |                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                           |
|-------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| **BIP**           | 080                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                       |
| **Date**          | 2026-12-22                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                |
| **Status**        | Implemented (`BIP080-D1`–`BIP080-D6` settled; `BIP080-I1`–`BIP080-I6` implemented)                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| **Depends on**    | WebAssembly 3.0 backend ([bip025_compile-to-wasm.md](bip025_compile-to-wasm.md)), `babblebabble` playground ([bip035_babblebabble.md](../03-in-progress/bip035_babblebabble.md)), standard library & bitwise ops ([bip051_standard-library.md](bip051_standard-library.md)), 2×3 capabilities ([bip053_unified-capabilities-alias-heap-and-typed-tree.md](bip053_unified-capabilities-alias-heap-and-typed-tree.md)), `babble-maven-plugin` ([bip055_multi-module-maven-and-babble-plugin.md](bip055_multi-module-maven-and-babble-plugin.md)), enumerations ([bip056_enums.md](bip056_enums.md)), and Wasm intrinsics & direct `array of byte` host transfers ([bip073_wasm-intrinsics-review-and-optimizations.md](bip073_wasm-intrinsics-review-and-optimizations.md)) |
| **Scope**         | Standalone Wasm-only Maven example `examples/doom/` implementing a clean-room Apache-2.0-licensed pure-Babble Doom engine (Episode 1 `E1M1`–`E1M9` playable on BSD-3-Clause Freedoom Phase 1 `freedoom1.wad` and compatible with `DOOM1.WAD`/`DOOM.WAD`), compiled to WebAssembly 3.0 (`doom.wasm`, zero Java backend), playable both in a dedicated browser page (`examples/doom/index.html`) and inside the `examples/babblebabble` playground via a configurable interpreted Babble launcher (`import("doom.ba")`).                                                                                                                                                                                                                                                    |
| **Compatibility** | Purely additive example and playground preset. Zero changes to Babble language semantics, `babble-runtime`, `babble-core`, or `babble-backend-jvm`; `babble-backend-wasm` requires no ABI changes because `WasmHostExports` already exports scalar functions and `axiom wasm.*` already marshals `array of byte` directly.                                                                                                                                                                                                                                                                                                                                                                                                                                                |

---

## 1. Motivation & Design Rationale

### 1.1 Why Pure-Babble Doom on WebAssembly 3.0?

Babble's WebAssembly 3.0 (`WasmGC`) backend (`BIP025`, `BIP071`, `BIP073`) and self-hosted browser playground (`examples/babblebabble`, `BIP035`) already run a 3D ray tracer (`examples/raytracer/raytracer_link.ba`) linked into the browser playground. A real-time 35 Hz Doom engine pushes a completely different axis of the compiler, language, and browser runtime:

1. **Interactive real-time WasmGC stress test**: per-frame BSP front-to-back traversal, column/span software rasterization (at both `320×200` and `640×400`), palette/colormap lookups, blockmap collision, monster AI, and packed `array of byte` framebuffer transfers (`_babble_bytes_*`, `BIP073-I4`) stress tight integer loops, mutable typed arrays, `enum` `br_table` dispatch (`BIP056`), and GC allocation discipline under strict frame-time budgets.
2. **Real-world binary parsing & asset pipelines**: parsing Doom IWAD archives (`PLAYPAL`, `COLORMAP`, `PNAMES`, `TEXTURE1`/`TEXTURE2`, column-post patches, flats, sprites, `THINGS`/`LINEDEFS`/`SIDEDEFS`/`VERTEXES`/`SEGS`/`SSECTORS`/`NODES`/`SECTORS`/`BLOCKMAP`, and 8-bit PCM `DS*` sound lumps) exercises clean-room systems programming in pure Babble.
3. **Interactive playground showcase**: just like `raytracer.wasm` links to `babblebabble-playground.wasm`, a minimal editable Babble launcher in the playground configures and launches compiled `doom.wasm` inside `playground-worker.js`, letting visitors tweak map, skill, resolution, starting loadout, and modifiers in Babble source and immediately play at full WasmGC speed.

### 1.2 License Hygiene (Apache-2.0 WITH LLVM-Exception)

Two legal boundaries shape this design:

1. **Clean-room engine source**: Original `linuxdoom` C source is GPL-2.0, which is incompatible with Babble's Apache-2.0 WITH LLVM-exception license. Every `.ba` source file in `examples/doom/` is written clean-room from public Doom WAD and gameplay specifications in idiomatic Babble.
2. **Permissive default IWAD (`freedoom1.wad`, BSD-3-Clause)**: Shareware `DOOM1.WAD` carries proprietary non-commercial redistribution restrictions, whereas **Freedoom: Phase 1 (`freedoom1.wad`)** is licensed under **BSD-3-Clause**, which is fully compatible with Apache-2.0 WITH LLVM-exception when Freedoom's copyright and license notice are preserved. Because both use the Doom 1 IWAD format (`E1M1`–`E1M9`), `examples/doom` defaults to `freedoom1.wad` (downloaded at dev/staging time, never committed to git) while also letting users drop/pick their own `DOOM1.WAD` or `DOOM.WAD` locally in the browser.

### 1.3 Goals and Non-Goals

**Goals (`BIP080-D1`–`D6`):**

1. Playable Episode 1 Doom (`E1M1`–`E1M9`) in 100% pure portable Babble compiled to WebAssembly 3.0 (`-target wasm-js -O2`), with no JVM backend or Java runtime wrapper.
2. Configurable internal software rendering resolution (`320×200` default and `640×400` 2× hi-res) with 4:3 crisp aspect-corrected presentation.
3. Complete Episode 1 rendering & gameplay: BSP wall/flat/sky/sprite rasterizer, colormap distance lighting & palette tints, spectre fuzz, screen melt wipe, scaled HUD/status bar, automap, title/menus/intermission, player physics & sliding collision, doors/lifts/stairs/crushers/floors/ceilings/lights/teleporters/hazards/switches/keys/exits, all Episode 1 weapons (fist, chainsaw, pistol, shotgun, chaingun, rocket launcher), barrels & splash damage, all Episode 1 monsters (Zombieman, Shotgun Guy, Imp, Demon, Spectre, Baron of Hell) with LOS/chase/infighting/drops, and browser `localStorage` save/load.
4. WAD `DS*` 8-bit PCM sound effects decoded in pure Babble with distance attenuation and stereo panning, played through the browser Web Audio API.
5. Both a standalone strict-CSP page (`examples/doom/index.html`) and a linked `examples/babblebabble` playground preset driven by an editable ~25-line interpreted Babble launcher (`import("doom.ba")`).
6. Offline-safe CI verification using a pure-Babble synthetic test IWAD (`selftest.wasm` under Node.js + strict-CSP headless Chrome smoke tests) plus `fetch_wad.sh` for SHA-256-verified local/staged `freedoom1.wad`.

**Non-goals:**

- **No JVM backend or Java CLI**: `examples/doom` targets WebAssembly 3.0 only.
- **No byte-for-byte `.LMP` demo-sync parity**: clean idiomatic Babble physics and RNG are preferred over bug-for-bug `linuxdoom` C quirks; title attract mode uses title/credits/camera preview rather than original `.LMP` demo lumps.
- **No MUS/MIDI music synthesizer in this BIP**: deferred behind a clean `SoundDriver` music hook so audio stays focused on authentic WAD PCM SFX.
- **No WAD binaries committed to git**: neither `freedoom1.wad` nor `DOOM1.WAD` is checked into version control.

---

## 2. Settled Design Decisions (`BIP080-D1`–`D6`)

|     ID      |                           Decision                            |                                                                                                                                                                                                                          Summary                                                                                                                                                                                                                          |
|-------------|---------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP080-D1` | **Clean-room Playable Episode 1 Doom (E1M1–E1M9)**            | Implement a clean-room Apache-2.0-compatible pure-Babble engine covering all 9 Episode 1 maps (walls, flats, sky, sprites, lighting/colormaps, spectre fuzz, HUD, automap, wipe, menus, intermission, E1 monsters/weapons, sector specials, saves) without `.LMP` demo-sync constraints or vanilla DOS static visplane/drawseg limits (so limit-removing `freedoom1.wad` maps run cleanly).                                                               |
| `BIP080-D2` | **BSD-3-Clause `freedoom1.wad` default + local `.wad` drop**  | Never commit WAD binaries to git. `examples/doom/fetch_wad.sh` downloads & SHA-256-verifies Freedoom Phase 1 (`freedoom1.wad`, BSD-3-Clause) into `target/` with `NOTICE-FREEDOOM.txt` for local `-dev-server` and staging. The browser checks IndexedDB → same-origin `./freedoom1.wad` (preserving strict `connect-src 'self'` CSP) → local `.wad` drag-and-drop / file picker (also accepting `DOOM1.WAD` / `DOOM.WAD`).                               |
| `BIP080-D3` | **Playground Babble launcher + standalone `index.html`**      | Compile `examples/doom/doom_wasm.ba` to `doom.wasm` (`-O2 -target wasm-js`). In `examples/babblebabble`, a short editable Babble preset imports `guest/doom.ba` to configure & launch `doom.wasm` via `wasm.doom.*` (`wasm_doom.ba`), after which `playground-worker.js` runs the 35 Hz `doom.wasm` loop at full WasmGC speed. The same `doom.wasm` powers standalone `examples/doom/index.html`.                                                         |
| `BIP080-D4` | **WAD PCM SFX via Web Audio API (music deferred)**            | Pure Babble parses 8-bit unsigned PCM `DS*` lumps, uploads decoded SFX buffers on demand via `wasm.doom_host.uploadSfx`, and dispatches `playSfx(sfxId, volume, pan)` with listener-relative distance attenuation & stereo panning for playback via Web Audio API (`AudioBufferSourceNode`, `StereoPannerNode`, `GainNode`).                                                                                                                              |
| `BIP080-D5` | **Configurable `320×200` / `640×400` & modern+classic input** | Support `320×200` (default) and `640×400` (2× hi-res, selectable in the Babble launcher or UI) with crisp 4:3 pixel scaling, WASD + Arrows + Shift run + Space/E use + Ctrl/LMB fire + `1`–`5` weapons + Tab automap + Esc menu + F6/F9 `localStorage` quicksave/load + click-to-Pointer-Lock mouse turning.                                                                                                                                              |
| `BIP080-D6` | **Offline-safe dogfood CI with synthetic test IWAD**          | Wire `examples/doom/pom.xml` (`format-check` + `compile-wasm`) into `ci_gate.sh --dogfood`, `.github/workflows/maven.yml`, `FrontendJsHygieneTestCase`, and `smoke_browser_pages.mjs`. `selftest.wasm` builds a compact valid IWAD in pure Babble to test both `320×200` and `640×400` rendering, physics, doors/switches, weapons, AI, HUD, automap, and save/load offline; browser smoke tests serve a generated synthetic `.wad` as `./freedoom1.wad`. |

---

## 3. Architecture & Data Flow

### 3.1 Dual Host Architecture

```mermaid
flowchart LR
    subgraph STANDALONE["Standalone (examples/doom/index.html)"]
        SUI["doom.js<br/>Canvas, Pointer Lock,<br/>Web Audio, IndexedDB/File"]
    end

    subgraph PLAYGROUND["Playground (examples/babblebabble/playground.html)"]
        PUI["playground.js<br/>Editor, Canvas, Input,<br/>Web Audio, WAD loader"]
        PWK["playground-worker.js<br/>Web Worker"]
        BB["babblebabble.wasm<br/>Interpreted doom launcher<br/>(guest/doom.ba -> wasm_doom.ba)"]
    end

    DW["doom.wasm<br/>Pure-Babble Doom Engine<br/>(examples/doom/doom_wasm.ba)"]

    SUI <-->|"scalar exports +<br/>wasm.doom_host.*"| DW
    PUI <-->|"postMessage<br/>(frames, keys, mouse, SFX, WAD)"| PWK
    PWK -->|"run launcher once"| BB
    BB -->|"wasm.doom.*<br/>(configure / launch)"| DW
    PWK <-->|"35 Hz tick / render / input /<br/>wasm.doom_host.*"| DW
```

### 3.2 Pure-Babble Module Layout (`examples/doom/`)

Every `.ba` module stays well below 1,000 LOC and passes `babble-maven-plugin:format-check`:

```mermaid
flowchart TD
    entry["doom_wasm.ba<br/>Scalar Wasm exports & wasm.doom_host.* bridge"]
    selftest["selftest.ba<br/>Offline Node.js Wasm test runner"]

    subgraph WAD["wad/ — Archive & Assets"]
        wad_reader["wad/wad.ba<br/>IWAD/PWAD directory, lump lookup, LE readers"]
        wad_gfx["wad/assets.ba<br/>PLAYPAL, COLORMAP, PNAMES, TEXTURE1/2, patches, flats, sprites, SFX"]
        wad_test["wad/test_wad.ba<br/>Pure-Babble synthetic IWAD generator"]
    end

    subgraph MATH["math/ — Fixed-Point & Geometry"]
        math_fp["math/tables.ba<br/>BAM angles, sin/cos/tan tables, deterministic RNG, bbox helpers"]
    end

    subgraph RENDER["render/ — Configurable 320x200 / 640x400 BSP Renderer"]
        r_fb["render/framebuffer.ba<br/>Indexed framebuffer, scaled patch blit, wipe, palette tints"]
        r_bsp["render/bsp.ba<br/>BSP front-to-back traversal, seg clipping, wall/masked/sky columns"]
        r_plane["render/planes.ba<br/>Visplane floor & ceiling flat rasterizer"]
        r_sprite["render/sprites.ba<br/>Sprite projection, drawseg clipping, depth sort, spectre fuzz"]
    end

    subgraph PLAY["play/ — Map, Physics, Specials, Weapons & AI"]
        p_types["play/types.ba<br/>Enums (Skill, WeaponKind, ThingKind, SectorSpecial), Map & Mobj structs"]
        p_map["play/map.ba<br/>Map lump loader (THINGS..BLOCKMAP), subsector lookup, LOS/blockmap"]
        p_move["play/physics.ba<br/>Player/mobj movement, sliding wall collision, step-up, pickups, damage"]
        p_spec["play/specials.ba<br/>Linedef triggers & sector thinkers (doors, lifts, stairs, crushers, lights, teleporters, exits)"]
        p_combat["play/combat.ba<br/>Weapons, hitscan, projectiles, barrels, splash damage, E1 monster AI"]
        p_save["play/save.ba<br/>Compact save/load serialization"]
    end

    subgraph UI["ui/ — HUD, Automap, Menus & Game State"]
        u_hud["ui/hud.ba<br/>Scaled status bar, face, numbers, pickup messages, weapon overlay"]
        u_map["ui/automap.ba<br/>2D vector automap (walls, doors, player arrow, zoom/follow)"]
        u_game["ui/game.ba<br/>Top-level GameState machine (title, menus, playing, wipe, intermission, victory)"]
    end

    entry --> u_game
    entry --> wad_reader
    selftest --> u_game
    selftest --> wad_test
    u_game --> u_hud
    u_game --> u_map
    u_game --> r_bsp
    u_game --> r_plane
    u_game --> r_sprite
    u_game --> r_fb
    u_game --> p_combat
    u_game --> p_spec
    u_game --> p_move
    u_game --> p_map
    u_game --> p_save
    p_combat --> p_move
    p_combat --> p_spec
    p_spec --> p_map
    p_move --> p_map
    p_map --> p_types
    p_map --> wad_reader
    p_map --> math_fp
    r_bsp --> r_plane
    r_bsp --> r_sprite
    r_bsp --> r_fb
    r_bsp --> wad_gfx
    r_bsp --> p_map
    r_plane --> r_fb
    r_plane --> wad_gfx
    r_sprite --> r_fb
    r_sprite --> wad_gfx
    wad_gfx --> wad_reader
```

### 3.3 Wasm Host ABI (`doom.wasm` ↔ JS & `babblebabble`)

Because `WasmHostExports` exports all top-level scalar `export def` functions directly and `axiom wasm.*` supports scalars, strings, and `array of byte` via `_babble_bytes_*`, `doom.wasm` needs zero compiler changes:

- **Host imports (`axiom wasm.doom_host.*`)**:
  - `getWadBytes(): mut unique array of byte` — pulls the loaded IWAD buffer (from IndexedDB, `./freedoom1.wad`, or user file drop) into WasmGC once on init.
  - `presentFrame(pixels: array of byte, palette: array of byte, width: int, height: int): void` — transfers the indexed 8-bit framebuffer (`64 KB` at `320×200`, `256 KB` at `640×400`) and active 768-byte RGB palette to JS for `Uint32Array` RGBA expansion and `putImageData`.
  - `uploadSfx(sfxId: int, sampleRate: int, pcm: array of byte): void` — uploads a decoded unsigned 8-bit PCM sound lump once on demand.
  - `playSfx(sfxId: int, volume: int, pan: int): void` — plays a previously uploaded sound effect (`volume` `0..255`, `pan` `-128..127`).
  - `saveSlot(slot: int, label: string, payload: array of byte): int` / `loadSlot(slot: int): mut unique (array of byte)?` — browser `localStorage` persistence.
- **Scalar Wasm exports (`export def` in `doom_wasm.ba`)**:
  - `configure(episode: int, map: int, skill: int, width: int, height: int, flags: int, mouseSensitivity: double): int` — configures launch parameters (`flags` bitmask: `1 = startImmediately`, `2 = godMode`, `4 = allWeapons`, `8 = noMonsters`, `16 = fastMonsters`, `32 = respawn`).
  - `initFromHostWad(): int` — loads the WAD via `getWadBytes()`, parses assets, and enters either the title screen or the configured `E1M<map>` immediately.
  - `tick(dtMs: int): int` — advances the fixed 35 Hz simulation accumulator, returns `1` if a new frame is ready (and calls `presentFrame`), `0` if skipped, `< 0` on fatal error.
  - `renderNow(): int` — renders and presents the current frame immediately.
  - `keyEvent(keyCode: int, pressed: int): int` — feeds normalized Doom key codes into the input queue.
  - `mouseDelta(dx: int, dy: int, buttons: int): int` — feeds Pointer Lock deltas & mouse buttons.
  - `triggerQuicksave(slot: int): int` / `triggerQuickload(slot: int): int` — direct quicksave/quickload triggers.
  - `getPlayerHealth(): int`, `getCurrentMap(): int`, `getTickCount(): int` — lightweight telemetry exports for status display and smoke tests.

### 3.4 Playground Launcher API (`examples/babblebabble/guest/doom.ba`)

In `examples/babblebabble/playground.html`, selecting the **Doom** preset loads a short, editable Babble script:

```babble
def doom = import("doom.ba")

# Launch pure-Babble Doom compiled to doom.wasm.
# Try changing map (1..9), skill, resolution (320x200 or 640x400), or cheats and click Run!
doom.launch(
    wad: "freedoom1.wad",
    map: 1,
    skill: doom.Skill.HURT_ME_PLENTY,
    width: 320,
    height: 200,
    startImmediately: true,
    godMode: false,
    allWeapons: false,
    noMonsters: false,
    mouseSensitivity: 1.0
)
```

`babblebabble` interprets this script once, calls `wasm.doom.setWad(wad)` (handled in `playground-worker.js` to resolve/fetch the WAD) and `wasm.doom.configure(...)` / `wasm.doom.launch()`, then exits cleanly. `playground-worker.js` retains the live `doom.wasm` instance and streams frames, audio triggers, and keyboard/Pointer-Lock input with `playground.js` until the user clicks **Stop** or runs another preset.

---

## 4. Implementation Plan (`BIP080-I1`–`BIP080-I6`)

|    Phase    |                                                                                                                                         Deliverable                                                                                                                                          |                                                                          Verification                                                                           |
|-------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `BIP080-I1` | `examples/doom/pom.xml`, `fetch_wad.sh` + BSD-3-Clause attribution, `wad/*.ba`, `math/tables.ba`, and `wad/test_wad.ba` synthetic IWAD builder                                                                                                                                               | `babble-maven-plugin:format-check` + `compile-wasm`; WAD parser round-trips synthetic IWAD & real `freedoom1.wad`                                               |
| `BIP080-I2` | Configurable `320×200` / `640×400` BSP software renderer (`render/*.ba`: framebuffer, walls, masked mid-textures, visplane flats, sky, sprites, fuzz, colormap lighting, palette tints, melt wipe)                                                                                           | `selftest.wasm` renders non-blank deterministic frames at both `320×200` and `640×400` with depth-correct walls, flats, sky, and sprites                        |
| `BIP080-I3` | Episode 1 gameplay engine (`play/*.ba`: map/blockmap loader, player physics/sliding/stairs, linedef triggers & sector thinkers, E1 weapons/hitscan/projectiles/barrels, E1 monsters/AI/infighting, pickups/keys/powerups, stereo SFX dispatch, save/load)                                    | `selftest.wasm` exercises movement, wall collision, doors/lifts/switches, firing weapons, damaging/killing monsters, pickups, exits, and save/load round-trip   |
| `BIP080-I4` | `ui/*.ba` (scaled status bar, HUD messages, automap, title/menus, intermission/victory), `doom_wasm.ba` Wasm host ABI, and full `selftest.ba`                                                                                                                                                | `mvn -B -f examples/doom/pom.xml package` + `node examples/doom/target/doom-selftest.mjs` passes cleanly                                                        |
| `BIP080-I5` | Standalone strict-CSP browser page (`examples/doom/index.html`, `doom.js`, `doom.css`) with IndexedDB/same-origin/file-drop WAD loading, Web Audio PCM SFX, Pointer Lock + keyboard controls, and `localStorage` saves                                                                       | `FrontendJsHygieneTestCase` passes; `smoke_browser_pages.mjs --doom examples/doom` passes under strict CSP; manual/local verification with real `freedoom1.wad` |
| `BIP080-I6` | `examples/babblebabble` playground integration (`pom.xml`, `wasm_doom.ba`, `wasm_playground.ba`, `guest/doom.ba`, `playground.html`, `playground.js`, `playground-worker.js`) + CI wiring (`ci_gate.sh`, `.github/workflows/maven.yml`, `smoke_browser_pages.mjs`, `README.md`, `AGENTS.md`) | `BabbleBabbleWasmTestCase`, `BabbleBabblePlaygroundIT`, `FrontendJsHygieneTestCase`, and `ci_gate.sh --dogfood` pass cleanly                                    |
