// Dedicated Web Worker for running babblebabble WebAssembly 3.0 programs off the UI thread.
let cachedMjsUrl = null;
let cachedLoader = null;

self.addEventListener('message', async (event) => {
  const { id, mjsUrl, wasmBytes, source } = event.data;
  const stdoutChunks = [];
  let resultText = '';
  let errorText = '';
  const t0 = performance.now();

  try {
    if (cachedMjsUrl !== mjsUrl || !cachedLoader) {
      cachedLoader = await import(mjsUrl);
      cachedMjsUrl = mjsUrl;
    }
    await cachedLoader.runWasmBytes(wasmBytes, {
      host: {
        playground: {
          getSource: () => source,
          writeOut: (s) => stdoutChunks.push(s),
          writeResult: (s) => {
            resultText = s;
          },
          writeError: (s) => {
            errorText = s;
          },
        },
      },
    });
  } catch (err) {
    errorText = err && err.message ? err.message : String(err);
  }

  const ms = (performance.now() - t0).toFixed(1);
  self.postMessage({
    id,
    stdout: stdoutChunks.join(''),
    result: resultText,
    error: errorText,
    ms,
  });
});
