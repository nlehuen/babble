// Cross-platform Node.js test orchestrator invoked by `mvn -f examples/doom/pom.xml verify` (BIP080).
// Auto-detects `--experimental-wasm-exnref`, runs the pure-Babble Wasm suites (`doom-selftest.mjs`),
// runs the `doom.wasm` host ABI suite (`node --test tests/doom_host.test.mjs`), and automatically
// runs the real-WAD multi-map soak when `target/freedoom1.wad` is present locally.

import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const THIS_DIR = path.dirname(fileURLToPath(import.meta.url));
const DOOM_DIR = path.resolve(THIS_DIR, '..');
const TARGET_DIR = path.join(DOOM_DIR, 'target');
const SELFTEST_MJS = path.join(TARGET_DIR, 'doom-selftest.mjs');
const HOST_TEST_MJS = path.join(THIS_DIR, 'doom_host.test.mjs');
const LOCAL_FREEDOOM = path.join(TARGET_DIR, 'freedoom1.wad');

const wasmArgs =
  spawnSync(process.execPath, ['--experimental-wasm-exnref', '-e', '']).status === 0
    ? ['--experimental-wasm-exnref']
    : [];

function runStep(label, args) {
  console.log(`\n==> ${label}`);
  const res = spawnSync(process.execPath, [...wasmArgs, ...args], {
    cwd: DOOM_DIR,
    stdio: 'inherit',
  });
  if (res.status !== 0) {
    process.exit(res.status || 1);
  }
}

const extraArgs = process.argv.slice(2).filter((a) => a.length > 0);

runStep('Pure-Babble Doom Wasm unit, subsystem, fuzz & soak suites', [SELFTEST_MJS, ...extraArgs]);
runStep('Doom Wasm host ABI suite (node:test)', ['--test', HOST_TEST_MJS]);

if (fs.existsSync(LOCAL_FREEDOOM)) {
  runStep('Local real-WAD soak & determinism check (target/freedoom1.wad)', [
    SELFTEST_MJS,
    '--check-wad',
    LOCAL_FREEDOOM,
  ]);
} else {
  console.log('\n==> Skipping real-WAD soak (examples/doom/target/freedoom1.wad not present; run ./examples/doom/fetch_wad.sh to enable)');
}
