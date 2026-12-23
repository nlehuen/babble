# Babble Doom (`examples/doom`)

Clean-room pure-Babble Doom engine compiled to **WebAssembly 3.0 (WasmGC)** (`BIP080`), playable both as a standalone browser page ([index.html](index.html)) and inside the self-hosted `babblebabble` browser playground ([../babblebabble/playground.html](../babblebabble/playground.html)) via an editable interpreted Babble launcher.

## Features

- **100% clean-room pure Babble** (`Apache-2.0 WITH LLVM-exception`), compiled with `babblec -O2 -target wasm-js` (no Java backend required).
- **BSD-3-Clause Freedoom Phase 1 (`freedoom1.wad`)** downloaded on demand via `fetch_wad.sh` (never committed to git) and served same-origin under strict `connect-src 'self'` CSP, with IndexedDB caching plus local `.wad` drag-and-drop / file picker supporting `DOOM1.WAD` and `DOOM.WAD`.
- **Configurable BSP software renderer**: `320×200` (classic) and `640×400` (2× hi-res) with 4:3 crisp pixelated presentation, perspective-correct walls & masked mid-textures, per-column floor/ceiling flats (limit-removing), sky columns, depth-clipped 8-angle sprites, colormap distance lighting, Spectre fuzz, palette tints, and classic melt screen wipe.
- **Playable Episode 1 (`E1M1`–`E1M9`)**: player movement/sliding/stairs/bobbing, doors/lifts/stairs/crushers/floors/ceilings/lights/teleporters/exits, all Episode 1 + Freedoom E1 weapons (`Fist`, `Chainsaw`, `Pistol`, `Shotgun`, `Chaingun`, `Rocket Launcher`, `Plasma Rifle`, `BFG9000`), explosive barrels, all Episode 1 monsters & infighting, pickups/keys/powerups, scaled HUD/status bar, 2D vector automap, interactive menu, `localStorage` quicksave/load, and Web Audio API stereo `DS*` PCM sound effects.

## Quick start & testing

```bash
# 1. Build and run the full Doom test suite (after `mvn -B install -DskipTests` in repo root):
#    format-check + doom.wasm + doom-selftest.wasm + 9 pure-Babble suites + node:test Wasm ABI suite
#    (also automatically runs the 36-map Freedoom soak if target/freedoom1.wad is present)
mvn -B -f examples/doom/pom.xml verify

# 2. Target specific pure-Babble suites/tests, list tests, or dump canonical PPM frames:
node --experimental-wasm-exnref examples/doom/target/doom-selftest.mjs --list
node --experimental-wasm-exnref examples/doom/target/doom-selftest.mjs --filter combat:: --verbose
node --experimental-wasm-exnref examples/doom/target/doom-selftest.mjs --filter render:: --dump-ppm /tmp/doom-ppm

# 3. Run the headless Chromium standalone + strict-CSP browser E2E suite:
node src/tools/smoke_browser_pages.mjs --doom examples/doom --require-browser

# 4. Download and SHA-256-verify Freedoom Phase 1 (BSD-3-Clause) into examples/doom/target/
./examples/doom/fetch_wad.sh

# 5. Serve locally with Babble's dev server and open http://127.0.0.1:8080/
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/doom -p 8080
```

### Test Suite Layout

- `examples/doom/tests/harness.ba` & `map_builder.ba`: reusable test runner (`--filter`, `--list`, `--verbose`, `--dump-ppm`), FNV-1a checksum helper, recording `HostPlatform`, and programmable synthetic WAD/map scenario builder.
- `examples/doom/tests/{math,wad_assets,render,physics,combat,specials,save,game_ui,fuzz_soak}_test.ba`: 9 modular pure-Babble suites covering trig/geometry/RNG, WAD/patch/sprite/SFX loading, BSP rendering invariants + canonical view checksums, physics/collision/pickups, weapons/projectiles/monster AI, all sector thinkers/specials, `BDM2` save/load + atomic corruption rollback, game/menu/episode/audio state machine, seeded WAD/save byte-mutation fuzzing, and 400-tic replay-determinism soaking.
- `examples/doom/tests/doom_host.test.mjs`: zero-dependency Node.js (`node:test`) tests exercising every `doom.wasm` scalar export and `wasm.doom_host.*` callback directly.
- `src/tools/smoke_browser_pages.mjs --doom` & `BabbleBabblePlaygroundIT`: headless Chromium E2E tests verifying strict CSP, keyboard/menu/`blur`, 4:3 fullscreen CSS, resolution switching, corrupt IndexedDB WAD recovery, and playground Stop/Run isolation.

## Licensing

- Engine source code under `examples/doom/`: **Apache-2.0 WITH LLVM-exception** (clean-room implementation from public Doom WAD and gameplay specifications).
- Default downloadable IWAD (`freedoom1.wad`, v0.13.0): **BSD-3-Clause** by the Freedoom project (see [NOTICE-FREEDOOM.txt](NOTICE-FREEDOOM.txt)).
