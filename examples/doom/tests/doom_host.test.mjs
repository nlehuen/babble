// Node.js Wasm 3.0 host ABI tests for compiled examples/doom/target/doom.wasm (BIP080).
// Verifies every exported scalar function and wasm.doom_host.* callback contract directly.

import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import { fileURLToPath, pathToFileURL } from 'node:url';

const THIS_DIR = path.dirname(fileURLToPath(import.meta.url));
const DOOM_DIR = path.resolve(THIS_DIR, '..');
const TARGET_DIR = path.join(DOOM_DIR, 'target');
const DOOM_MJS = path.join(TARGET_DIR, 'doom.mjs');
const DOOM_WASM = path.join(TARGET_DIR, 'doom.wasm');
const SELFTEST_MJS = path.join(TARGET_DIR, 'doom-selftest.mjs');

function detectNodeWasmArgs() {
  return spawnSync(process.execPath, ['--experimental-wasm-exnref', '-e', '']).status === 0
    ? ['--experimental-wasm-exnref']
    : [];
}

function buildSyntheticIwadBytes() {
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'babble-doom-host-test-'));
  try {
    const outWad = path.join(tmpDir, 'synthetic.wad');
    const res = spawnSync(
      process.execPath,
      [...detectNodeWasmArgs(), SELFTEST_MJS, '--write-wad', outWad],
      { encoding: 'utf8' },
    );
    assert.equal(res.status, 0, 'doom-selftest --write-wad failed: ' + res.stderr + res.stdout);
    return new Uint8Array(fs.readFileSync(outWad));
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
  }
}

function u8ToWasmBytes(ex, u8) {
  const arr = ex._babble_bytes_new(u8.length | 0);
  for (let i = 0; i < u8.length; i++) {
    ex._babble_bytes_set_u8(arr, i, u8[i]);
  }
  return arr;
}

function wasmBytesToU8(ex, arr) {
  if (!arr) return new Uint8Array(0);
  const len = ex._babble_bytes_len(arr) | 0;
  const out = new Uint8Array(len);
  for (let i = 0; i < len; i++) {
    out[i] = ex._babble_bytes_get_u8(arr, i) & 0xff;
  }
  return out;
}

async function createDoomInstance(wadBytes) {
  const loader = await import(pathToFileURL(DOOM_MJS).href);
  const wasmBytes = fs.readFileSync(DOOM_WASM);
  const frames = [];
  const uploadedSfx = [];
  const playedSfx = [];
  const saves = new Map();
  let inst = null;

  inst = await loader.instantiateBabble(wasmBytes, {
    imports: {
      doom_host: {
        getWadBytes() {
          if (!wadBytes) return null;
          return u8ToWasmBytes(inst.exports, wadBytes);
        },
        presentFrame(pixArr, palArr, w, h) {
          frames.push({
            width: w,
            height: h,
            pixels: wasmBytesToU8(inst.exports, pixArr),
            palette: wasmBytesToU8(inst.exports, palArr),
          });
        },
        uploadSfx(sfxId, sampleRate, pcmArr) {
          uploadedSfx.push({
            sfxId,
            sampleRate,
            pcm: wasmBytesToU8(inst.exports, pcmArr),
          });
        },
        playSfx(sfxId, volume, pan) {
          playedSfx.push({ sfxId, volume, pan });
        },
        saveSlot(slot, _label, payloadArr) {
          saves.set(slot, wasmBytesToU8(inst.exports, payloadArr));
          return 1;
        },
        loadSlot(slot) {
          const buf = saves.get(slot);
          if (!buf) return null;
          return u8ToWasmBytes(inst.exports, buf);
        },
      },
    },
  });

  const st = inst.exports._babble_run();
  assert.equal(st, 0, '_babble_run() should exit cleanly');
  return { ex: inst.exports, frames, uploadedSfx, playedSfx, saves };
}

const SYNTHETIC_WAD = buildSyntheticIwadBytes();

test('uninitialized doom.wasm exports return safe sentinel codes', async () => {
  const { ex } = await createDoomInstance(null);
  assert.equal(ex.tick(16), -1);
  assert.equal(ex.renderNow(), -1);
  assert.equal(ex.keyEvent(1, 1), -1);
  assert.equal(ex.mouseDelta(4, 0, 0), -1);
  assert.equal(ex.clearInput(), -1);
  assert.equal(ex.triggerQuicksave(0), 0);
  assert.equal(ex.triggerQuickload(0), 0);
  assert.equal(ex.initFromHostWad(), -1, 'null host WAD returns -1');
});

test('corrupt host WAD bytes fail cleanly during initFromHostWad', async () => {
  const garbage = new Uint8Array([60, 104, 116, 109, 108, 62, 52, 48, 52, 60, 47, 104]);
  const { ex } = await createDoomInstance(garbage);
  assert.throws(() => {
    ex.initFromHostWad();
  });
});

test('configure, initFromHostWad, presentation, input, SFX, resolution, and save/load ABI', async () => {
  const { ex, frames, uploadedSfx, playedSfx, saves } = await createDoomInstance(SYNTHETIC_WAD);

  // Configure: episode=1, map=1, skill=3, 320x200, flags=1 (startImmediately)
  assert.equal(ex.configure(1, 1, 3, 320, 200, 1, 1.0), 0);
  const lumps = ex.initFromHostWad();
  assert.ok(lumps >= 60, 'expected >= 60 lumps, got ' + lumps);
  assert.equal(ex.getWidth(), 320);
  assert.equal(ex.getHeight(), 200);
  assert.equal(ex.getCurrentEpisode(), 1);
  assert.equal(ex.getCurrentMap(), 1);
  assert.equal(ex.getPlayerHealth(), 100);
  assert.equal(ex.getPlayerArmor(), 0);
  assert.equal(ex.isMenuOpen(), 0);

  // Initial frame presented with exact 320*200 pixels and 768-byte RGB palette
  assert.equal(frames.length, 1);
  assert.equal(frames[0].width, 320);
  assert.equal(frames[0].height, 200);
  assert.equal(frames[0].pixels.length, 320 * 200);
  assert.equal(frames[0].palette.length, 768);

  // Switch resolution to 640x400 via host export
  assert.equal(ex.setResolution(640, 400), 640);
  assert.equal(ex.getWidth(), 640);
  assert.equal(ex.getHeight(), 400);
  const hiFrame = frames[frames.length - 1];
  assert.equal(hiFrame.width, 640);
  assert.equal(hiFrame.height, 400);
  assert.equal(hiFrame.pixels.length, 640 * 400);

  // Fire weapon & advance simulation -> ticks advance, SFX uploaded & played with valid ranges
  assert.equal(ex.keyEvent(7, 1), 0); // KEY_FIRE down
  assert.equal(ex.mouseDelta(8, 0, 1), 0);
  let tickedFrames = 0;
  for (let i = 0; i < 6; i++) {
    tickedFrames += ex.tick(30);
  }
  assert.ok(tickedFrames >= 5, 'expected >= 5 rendered ticks, got ' + tickedFrames);
  assert.ok(ex.getTickCount() >= 5, 'tickCount advanced');
  assert.equal(ex.clearInput(), 0);

  assert.ok(uploadedSfx.length >= 1, 'expected at least 1 uploaded SFX');
  for (const s of uploadedSfx) {
    assert.ok(s.sampleRate >= 3000 && s.sampleRate <= 96000, 'valid SFX sampleRate: ' + s.sampleRate);
    assert.ok(s.pcm.length > 0, 'non-empty SFX PCM buffer');
  }
  assert.ok(playedSfx.length >= 1, 'expected at least 1 played SFX');
  for (const ev of playedSfx) {
    assert.ok(ev.volume >= 0 && ev.volume <= 255, 'valid SFX volume: ' + ev.volume);
    assert.ok(ev.pan >= -128 && ev.pan <= 127, 'valid SFX pan: ' + ev.pan);
  }

  // Toggle menu via KEY_ESC (11)
  assert.equal(ex.keyEvent(11, 1), 0);
  assert.equal(ex.keyEvent(11, 0), 0);
  ex.tick(30);
  assert.equal(ex.isMenuOpen(), 1);
  assert.equal(ex.keyEvent(11, 1), 0);
  assert.equal(ex.keyEvent(11, 0), 0);
  ex.tick(30);
  assert.equal(ex.isMenuOpen(), 0);

  // Quicksave / quickload round-trip + corrupt save slot rollback
  assert.equal(ex.triggerQuicksave(0), 1);
  assert.ok(saves.has(0) && saves.get(0).length > 100, 'slot 0 save payload written');
  assert.equal(ex.triggerQuickload(0), 1);

  const hpBefore = ex.getPlayerHealth();
  saves.set(1, new Uint8Array([50, 77, 68, 66, 1, 0, 0, 0, 1, 0, 0, 0, 3, 0, 0, 0, 0, 0]));
  assert.equal(ex.triggerQuickload(1), 0, 'corrupt save slot returns 0');
  assert.equal(ex.getPlayerHealth(), hpBefore, 'corrupt quickload leaves live player HP intact');
});
