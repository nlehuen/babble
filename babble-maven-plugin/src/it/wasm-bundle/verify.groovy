File wasm = new File(basedir, "target/wasm-bundle-1.0-SNAPSHOT.wasm")
File mjs = new File(basedir, "target/wasm-bundle-1.0-SNAPSHOT.mjs")
assert wasm.isFile() : "Missing .wasm: " + wasm
assert mjs.isFile() : "Missing .mjs: " + mjs

Process proc = new ProcessBuilder("node", mjs.getAbsolutePath())
        .redirectErrorStream(true)
        .start()
String out = proc.inputStream.getText("UTF-8")
int rc = proc.waitFor()
assert rc == 0 : "node failed (exit " + rc + "): " + out
assert out.trim() == "Wasm sum: 55" : "Unexpected output: " + out
