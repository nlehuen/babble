package org.babblelang.runtime.wasm;

/**
 * Generates the WebGPU / WGSL host runtime helper snippet embedded inside {@link WasmJsGlueGen}'s
 * ES module glue ({@code BIP092-D4}, {@code BIP092-D5}, {@code BIP092-D6}, {@code BIP092-D7},
 * {@code BIP092-D11}, {@code BIP092-D12}).
 *
 * <p>Kept in a dedicated helper class so {@link WasmJsGlueGen} stays comfortably below the 1,250
 * LOC soft limit.
 */
final class WasmJsWebGpuGlueGen {

    private WasmJsWebGpuGlueGen() {}

    /**
     * JS runtime implementation of the {@code babble_gpu} import namespace, adapter/device
     * initialization, lazy {@code GPUComputePipeline} caching, size-bucketed {@code GPUBuffer} pool
     * with encoder-fenced reclamation, command-buffer batching, 256-byte storage binding offset
     * alignment, and WebAssembly JSPI ({@code WebAssembly.Suspending}) synchronous readback.
     */
    static final String JS_WEBGPU_RUNTIME =
            """
            const _GPU_DEFAULT_BUDGET_BYTES = 256 * 1024 * 1024;
            const _GPU_BATCH_FLUSH_PASSES = 64;

            function _createBabbleGpuImports(debugState) {
              const st = {
                available: 0,
                device: null,
                adapterName: "",
                maxBufferSize: 0,
                maxStorageBindings: 8,
                minStorageOffsetAlign: 256,
                vramUsedBytes: 0,
                vramBudgetBytes: _GPU_DEFAULT_BUDGET_BYTES,
                explicitBudgetSet: false,
                nextBufId: 1,
                buffers: new Map(),      // bufId -> { buf, size }
                freeBuckets: new Map(),  // bucketSize -> GPUBuffer[]
                pendingReclaim: [],      // { buf, size }[] promoted to freeBuckets on encoder submit
                stagingFree: new Map(),  // bucketSize -> GPUBuffer[]
                uniformFree: new Map(),  // bucketSize -> GPUBuffer[]
                pendingUniforms: [],     // { buf, size }[] recycled on encoder submit
                pipelines: new Map(),    // kernelId -> GPUComputePipeline
                shaderCodes: new Map(),  // kernelId -> string
                encoder: null,
                pendingPasses: 0,
                lostReason: null,
              };
              debugState.gpuState = st;

              const _align4 = (n) => Math.max(4, ((n | 0) + 3) & ~3);
              const _bucketSize = (n) => {
                const a = Math.max(64, _align4(n));
                let p = 64;
                while (p < a && p < 0x40000000) p <<= 1;
                return p >= a ? p : _align4(n);
              };

              const _evictPoolToTarget = (targetBytes) => {
                for (const [, list] of st.freeBuckets) {
                  while (list.length > 0 && st.vramUsedBytes > targetBytes) {
                    const b = list.pop();
                    st.vramUsedBytes = Math.max(0, st.vramUsedBytes - b.size);
                    try { b.destroy(); } catch {}
                  }
                  if (st.vramUsedBytes <= targetBytes) break;
                }
              };

              const _submitEncoder = () => {
                if (st.encoder && st.device) {
                  const cmd = st.encoder.finish();
                  st.encoder = null;
                  st.pendingPasses = 0;
                  st.device.queue.submit([cmd]);
                }
                while (st.pendingReclaim.length > 0) {
                  const item = st.pendingReclaim.pop();
                  let list = st.freeBuckets.get(item.size);
                  if (!list) { list = []; st.freeBuckets.set(item.size, list); }
                  list.push(item.buf);
                }
                while (st.pendingUniforms.length > 0) {
                  const u = st.pendingUniforms.pop();
                  let list = st.uniformFree.get(u.size);
                  if (!list) { list = []; st.uniformFree.set(u.size, list); }
                  list.push(u.buf);
                }
                if (st.vramUsedBytes > st.vramBudgetBytes) {
                  _evictPoolToTarget(st.vramBudgetBytes);
                }
              };

              const _acquireUniform = (byteLen) => {
                const sz = Math.max(16, (byteLen + 15) & ~15);
                const list = st.uniformFree.get(sz);
                let ubuf = list && list.length > 0 ? list.pop() : null;
                if (!ubuf) {
                  // GPUBufferUsage: UNIFORM (0x40) | COPY_DST (0x08) = 0x48
                  ubuf = st.device.createBuffer({ size: sz, usage: 0x48 });
                }
                st.pendingUniforms.push({ buf: ubuf, size: sz });
                return ubuf;
              };

              const _memU8 = () => {
                const ex = debugState.exports;
                if (!ex || !ex._babble_mem) throw new Error("Missing _babble_mem export for WebGPU DMA");
                return new Uint8Array(ex._babble_mem.buffer);
              };

              const _asyncReadback = async (bufId, srcOff, memPtr, byteLen) => {
                const len = byteLen >>> 0;
                if (len === 0) return;
                if (!st.device) {
                  throw new Error("WebGPU device lost before tensor readback: " + (st.lostReason || "GPUDevice unavailable"));
                }
                const entry = st.buffers.get(bufId | 0);
                if (!entry) throw new Error("Invalid WebGPU buffer handle: " + bufId);
                const copyLen = _align4(len);
                const sBucket = _bucketSize(copyLen);
                let sList = st.stagingFree.get(sBucket);
                let staging = sList && sList.length > 0 ? sList.pop() : null;
                if (!staging) {
                  // GPUBufferUsage: MAP_READ (0x01) | COPY_DST (0x08) = 0x09
                  staging = st.device.createBuffer({ size: sBucket, usage: 0x09 });
                }
                if (!st.encoder) st.encoder = st.device.createCommandEncoder();
                st.encoder.copyBufferToBuffer(entry.buf, srcOff >>> 0, staging, 0, copyLen);
                _submitEncoder();
                await staging.mapAsync(1); // GPUMapMode.READ = 1
                try {
                  const mapped = new Uint8Array(staging.getMappedRange(0, copyLen));
                  // Always acquire fresh _babble_mem.buffer view after async await (BIP089-D7 / BIP092-D4)!
                  _memU8().set(mapped.subarray(0, len), memPtr >>> 0);
                } finally {
                  staging.unmap();
                  if (!sList) { sList = []; st.stagingFree.set(sBucket, sList); }
                  sList.push(staging);
                }
              };

              const _releaseBufId = (bufId) => {
                const id = bufId | 0;
                const entry = st.buffers.get(id);
                if (!entry) return;
                st.buffers.delete(id);
                if (st.encoder) {
                  st.pendingReclaim.push(entry);
                } else {
                  let list = st.freeBuckets.get(entry.size);
                  if (!list) { list = []; st.freeBuckets.set(entry.size, list); }
                  list.push(entry.buf);
                  if (st.vramUsedBytes > st.vramBudgetBytes) {
                    _evictPoolToTarget(st.vramBudgetBytes);
                  }
                }
              };

              const _finalizer = typeof globalThis.FinalizationRegistry === "function"
                ? new globalThis.FinalizationRegistry((id) => _releaseBufId(id))
                : null;

              return {
                _state: st,
                _asyncReadback,
                _submitEncoder,
                available: () => st.available | 0,
                device_name: () => st.adapterName,
                max_buffer_size: () => BigInt(st.maxBufferSize),
                vram_used_bytes: () => BigInt(st.vramUsedBytes),
                set_vram_budget: (bytes) => {
                  const b = Number(bytes);
                  st.explicitBudgetSet = b > 0;
                  st.vramBudgetBytes = b > 0 ? b : _GPU_DEFAULT_BUDGET_BYTES;
                  if (st.vramUsedBytes > st.vramBudgetBytes) {
                    _submitEncoder();
                    _evictPoolToTarget(st.vramBudgetBytes);
                  }
                },
                track_gc: (obj, bufId) => {
                  if (_finalizer && obj !== null && obj !== undefined) {
                    try { _finalizer.register(obj, bufId | 0); } catch {}
                  }
                },
                register_wgsl: (kernelId, memPtr, byteLen) => {
                  if (!st.device) return;
                  const id = kernelId | 0;
                  if (st.pipelines.has(id)) return;
                  const raw = _memU8().subarray(memPtr >>> 0, (memPtr >>> 0) + (byteLen >>> 0));
                  const code = new TextDecoder().decode(raw);
                  st.shaderCodes.set(id, code);
                  const mod = st.device.createShaderModule({ label: "babble_k" + id, code });
                  const pipe = st.device.createComputePipeline({
                    label: "babble_p" + id,
                    layout: "auto",
                    compute: { module: mod, entryPoint: "main" },
                  });
                  st.pipelines.set(id, pipe);
                },
                alloc: (byteLen, usage) => {
                  if (!st.device) throw new Error("WebGPU device unavailable");
                  const sz = _bucketSize(byteLen >>> 0);
                  if (sz > st.maxBufferSize) {
                    throw new Error("java.lang.OutOfMemoryError: Requested GPU buffer (" + sz + " B) exceeds maxBufferSize (" + st.maxBufferSize + " B)");
                  }
                  let list = st.freeBuckets.get(sz);
                  let gbuf = list && list.length > 0 ? list.pop() : null;
                  const reused = gbuf !== null;
                  if (!gbuf) {
                    if (st.vramUsedBytes + sz > st.vramBudgetBytes) {
                      _submitEncoder();
                      _evictPoolToTarget(Math.max(0, st.vramBudgetBytes - sz));
                      list = st.freeBuckets.get(sz);
                      gbuf = list && list.length > 0 ? list.pop() : null;
                    }
                    if (!gbuf) {
                      if (st.explicitBudgetSet && st.vramUsedBytes + sz > st.vramBudgetBytes) {
                        throw new Error(
                          "java.lang.OutOfMemoryError: GPU VRAM budget exceeded: requested " +
                          sz + " B with " + st.vramUsedBytes + " B in use (budget " + st.vramBudgetBytes + " B)"
                        );
                      }
                      // GPUBufferUsage: STORAGE (0x80) | COPY_SRC (0x04) | COPY_DST (0x08) = 0x8C
                      gbuf = st.device.createBuffer({ size: sz, usage: 0x8C });
                      st.vramUsedBytes += sz;
                    } else if ((usage & 1) !== 0) {
                      if (!st.encoder) st.encoder = st.device.createCommandEncoder();
                      st.encoder.clearBuffer(gbuf, 0, sz);
                    }
                  } else if ((usage & 1) !== 0) {
                    if (!st.encoder) st.encoder = st.device.createCommandEncoder();
                    st.encoder.clearBuffer(gbuf, 0, sz);
                  }
                  void reused;
                  const id = st.nextBufId++;
                  st.buffers.set(id, { buf: gbuf, size: sz });
                  return id;
                },
                upload: (bufId, dstOff, memPtr, byteLen) => {
                  if (!st.device) return;
                  const entry = st.buffers.get(bufId | 0);
                  if (!entry) throw new Error("Invalid WebGPU buffer handle: " + bufId);
                  const len = _align4(byteLen >>> 0);
                  // Flush open encoder before queue.writeBuffer so queued writes never precede already-recorded passes!
                  if (st.encoder) _submitEncoder();
                  const mem = _memU8();
                  st.device.queue.writeBuffer(entry.buf, dstOff >>> 0, mem, memPtr >>> 0, len);
                },
                readback: (_bufId, _srcOff, _memPtr, _byteLen) => {
                  throw new Error("WebGPU synchronous readback requires WebAssembly JSPI");
                },
                release: (bufId) => {
                  _releaseBufId(bufId);
                },
                dispatch: (kernelId, uniPtr, uniLen, bufIdsPtr, bufCount, wgX, wgY, wgZ) => {
                  if (!st.device) throw new Error("WebGPU device unavailable");
                  const pipe = st.pipelines.get(kernelId | 0);
                  if (!pipe) throw new Error("Unregistered WGSL kernelId: " + kernelId);
                  const mem = _memU8();
                  const dv = new DataView(mem.buffer);
                  const uLen = _align4(uniLen >>> 0);
                  const ubuf = _acquireUniform(uLen);
                  // Note: _acquireUniform allocates a fresh/unreferenced uniform buffer per pass so
                  // queue.writeBuffer safely populates it before _submitEncoder() runs all passes!
                  st.device.queue.writeBuffer(ubuf, 0, mem, uniPtr >>> 0, uLen);

                  const count = bufCount | 0;
                  const entries = new Array(count + 1);
                  entries[0] = { binding: 0, resource: { buffer: ubuf, offset: 0, size: uLen } };
                  const alignMask = ~(st.minStorageOffsetAlign - 1);
                  for (let i = 0; i < count; i++) {
                    // Each descriptor at bufIdsPtr + i * 8: [bufId: i32, rawByteOffset: i32]
                    const base = (bufIdsPtr >>> 0) + i * 8;
                    const bid = dv.getInt32(base, true);
                    const rawOff = dv.getInt32(base + 4, true) >>> 0;
                    const bEntry = st.buffers.get(bid);
                    if (!bEntry) throw new Error("Invalid WebGPU buffer handle in dispatch: " + bid);
                    const alignedOff = rawOff & alignMask;
                    entries[i + 1] = {
                      binding: i + 1,
                      resource: { buffer: bEntry.buf, offset: alignedOff, size: bEntry.size - alignedOff },
                    };
                  }
                  const bg = st.device.createBindGroup({ layout: pipe.getBindGroupLayout(0), entries });
                  if (!st.encoder) st.encoder = st.device.createCommandEncoder();
                  const pass = st.encoder.beginComputePass();
                  pass.setPipeline(pipe);
                  pass.setBindGroup(0, bg);
                  pass.dispatchWorkgroups(wgX >>> 0, wgY >>> 0, wgZ >>> 0);
                  pass.end();
                  st.pendingPasses++;
                  if (st.pendingPasses >= _GPU_BATCH_FLUSH_PASSES) {
                    _submitEncoder();
                  }
                },
                copy_buf: (srcId, srcOff, dstId, dstOff, byteLen) => {
                  if (!st.device) return;
                  const s = st.buffers.get(srcId | 0);
                  const d = st.buffers.get(dstId | 0);
                  if (!s || !d) throw new Error("Invalid WebGPU buffer handle in copy_buf");
                  if (!st.encoder) st.encoder = st.device.createCommandEncoder();
                  st.encoder.copyBufferToBuffer(s.buf, srcOff >>> 0, d.buf, dstOff >>> 0, _align4(byteLen >>> 0));
                },
                flush: () => {
                  _submitEncoder();
                },
              };
            }

            async function _initBabbleWebGpu(imports, hostState, options, gpuMode) {
              const gpuImp = imports.babble_gpu;
              if (!gpuImp) return;
              const st = gpuImp._state;
              const effectiveMode = options.gpuMode ?? gpuMode ?? "none";
              if (effectiveMode === "none" && !options.gpu) return;
              const hasJspi = typeof WebAssembly.Suspending === "function" && typeof WebAssembly.promising === "function";
              const gpuApi = options.gpu !== undefined ? options.gpu : (globalThis.navigator?.gpu ?? null);
              if (!gpuApi) {
                if (effectiveMode === "webgpu" || options.requireGpu) {
                  throw new Error("WebGPU unavailable: navigator.gpu / options.gpu is missing (--gpu=webgpu)");
                }
                return;
              }
              if (!hasJspi && typeof options.gpuSyncReadback !== "function") {
                if (effectiveMode === "webgpu" || options.requireGpu) {
                  throw new Error("WebGPU synchronous readback requires WebAssembly JSPI (pass --experimental-wasm-jspi on Node.js 24, or run in a JSPI-capable browser)");
                }
                return;
              }
              let adapter = null;
              let device = null;
              let availMask = 1;
              let lastGpuErr = null;
              for (let attempt = 0; attempt < 3; attempt++) {
                try {
                  adapter = await gpuApi.requestAdapter({
                    powerPreference: options.gpuPowerPreference ?? "high-performance",
                  });
                  if (!adapter) {
                    adapter = await gpuApi.requestAdapter();
                  }
                  if (!adapter) {
                    adapter = await gpuApi.requestAdapter({ forceFallbackAdapter: true });
                  }
                  if (!adapter) {
                    if (attempt < 2) {
                      await new Promise((r) => setTimeout(r, 150 * (attempt + 1)));
                      continue;
                    }
                    break;
                  }
                  const reqFeatures = [];
                  availMask = 1;
                  if (adapter.features && adapter.features.has("shader-f16")) {
                    reqFeatures.push("shader-f16");
                    availMask |= 2;
                  }
                  if (adapter.features && adapter.features.has("subgroups")) {
                    reqFeatures.push("subgroups");
                    availMask |= 4;
                  }
                  const reqLimits = {};
                  const lim = adapter.limits;
                  if (lim) {
                    if (lim.maxStorageBuffersPerShaderStage > 8) {
                      reqLimits.maxStorageBuffersPerShaderStage = Math.min(lim.maxStorageBuffersPerShaderStage, 16);
                    }
                    if (lim.maxBufferSize > 268435456) {
                      reqLimits.maxBufferSize = lim.maxBufferSize;
                    }
                    if (lim.maxStorageBufferBindingSize > 134217728) {
                      reqLimits.maxStorageBufferBindingSize = lim.maxStorageBufferBindingSize;
                    }
                  }
                  device = await adapter.requestDevice({
                    requiredFeatures: reqFeatures,
                    requiredLimits: reqLimits,
                  });
                  lastGpuErr = null;
                  break;
                } catch (e) {
                  lastGpuErr = e;
                  adapter = null;
                  device = null;
                  if (attempt < 2) {
                    await new Promise((r) => setTimeout(r, 150 * (attempt + 1)));
                  }
                }
              }
              if (!device) {
                if (effectiveMode === "webgpu" || options.requireGpu) {
                  throw lastGpuErr || new Error("WebGPU requestAdapter() returned null (--gpu=webgpu)");
                }
                return;
              }
              st.device = device;
              st.available = availMask;
              const info = adapter.info ?? device.adapterInfo ?? null;
              st.adapterName = info
                ? ([info.vendor, info.architecture, info.device, info.description].filter(Boolean).join(" ") || "WebGPU Adapter")
                : "WebGPU Adapter";
              st.maxBufferSize = device.limits?.maxBufferSize ?? 268435456;
              st.maxStorageBindings = device.limits?.maxStorageBuffersPerShaderStage ?? 8;
              st.minStorageOffsetAlign = Math.max(256, device.limits?.minStorageBufferOffsetAlignment ?? 256);
              if (options.vramBudgetBytes > 0) {
                st.vramBudgetBytes = Number(options.vramBudgetBytes);
              }
              if (device.lost && typeof device.lost.then === "function") {
                device.lost.then((lostInfo) => {
                  st.available = 0;
                  st.device = null;
                  st.encoder = null;
                  st.pendingPasses = 0;
                  st.vramUsedBytes = 0;
                  st.freeBuckets.clear();
                  st.pendingReclaim.length = 0;
                  st.stagingFree.clear();
                  st.uniformFree.clear();
                  st.pendingUniforms.length = 0;
                  st.lostReason = lostInfo?.message || "GPUDevice lost";
                });
              }
              if (hasJspi) {
                gpuImp.readback = new WebAssembly.Suspending(gpuImp._asyncReadback);
                hostState.usesJspi = true;
              } else if (typeof options.gpuSyncReadback === "function") {
                const syncFn = options.gpuSyncReadback;
                gpuImp.readback = (bufId, srcOff, memPtr, byteLen) => syncFn(st, bufId, srcOff, memPtr, byteLen);
              }
            }
            """;
}
