# Babble Doom (`examples/doom`)

Clean-room pure-Babble Doom engine compiled to **WebAssembly 3.0 (WasmGC)** (`BIP080`), playable both as a standalone browser page ([index.html](index.html)) and inside the self-hosted `babblebabble` browser playground ([../babblebabble/playground.html](../babblebabble/playground.html)) via an editable interpreted Babble launcher.

## Features

- **100% clean-room pure Babble** (`Apache-2.0 WITH LLVM-exception`), compiled with `babblec -O2 -target wasm-js` (no Java backend required).
- **BSD-3-Clause Freedoom Phase 1 (`freedoom1.wad`)** downloaded on demand via `fetch_wad.sh` (never committed to git) and served same-origin under strict `connect-src 'self'` CSP, with IndexedDB caching plus local `.wad` drag-and-drop / file picker supporting `DOOM1.WAD` and `DOOM.WAD`.
- **Configurable BSP software renderer**: `320×200` (classic) and `640×400` (2× hi-res) with 4:3 crisp pixelated presentation, perspective-correct walls & masked mid-textures, per-column floor/ceiling flats (limit-removing), sky columns, depth-clipped 8-angle sprites, colormap distance lighting, Spectre fuzz, palette tints, and classic melt screen wipe.
- **Playable Episode 1 (`E1M1`–`E1M9`)**: player movement/sliding/stairs/bobbing, doors/lifts/stairs/crushers/floors/ceilings/lights/teleporters/exits, all Episode 1 + Freedoom E1 weapons (`Fist`, `Chainsaw`, `Pistol`, `Shotgun`, `Chaingun`, `Rocket Launcher`, `Plasma Rifle`, `BFG9000`), explosive barrels, all Episode 1 monsters & infighting, pickups/keys/powerups, scaled HUD/status bar, 2D vector automap, interactive menu, `localStorage` quicksave/load, and Web Audio API stereo `DS*` PCM sound effects.

## Quick start

```bash
# 1. Build doom.wasm and doom-selftest.wasm (after `mvn -B install -DskipTests` in repo root)
mvn -B -f examples/doom/pom.xml package

# 2. Run the offline pure-Babble synthetic IWAD self-test on Node.js 24+
node --experimental-wasm-exnref examples/doom/target/doom-selftest.mjs

# 3. Download and SHA-256-verify Freedoom Phase 1 (BSD-3-Clause) into examples/doom/target/
./examples/doom/fetch_wad.sh

# 4. (Optional) Verify all 9 real Freedoom E1M1-E1M9 maps in Node.js WasmGC
node --experimental-wasm-exnref examples/doom/target/doom-selftest.mjs --check-wad examples/doom/target/freedoom1.wad

# 5. Serve locally with Babble's dev server and open http://127.0.0.1:8080/
java -jar babble-cli/target/babble-cli-1.0-SNAPSHOT.jar -dev-server -d examples/doom -p 8080
```

## Licensing

- Engine source code under `examples/doom/`: **Apache-2.0 WITH LLVM-exception** (clean-room implementation from public Doom WAD and gameplay specifications).
- Default downloadable IWAD (`freedoom1.wad`, v0.13.0): **BSD-3-Clause** by the Freedoom project (see [NOTICE-FREEDOOM.txt](NOTICE-FREEDOOM.txt)).
