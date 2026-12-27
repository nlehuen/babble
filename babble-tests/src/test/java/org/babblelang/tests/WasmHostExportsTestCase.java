package org.babblelang.tests;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.stream.Collectors;
import javax.script.SimpleScriptContext;
import org.babblelang.analysis.model.CompilationTarget;
import org.babblelang.backend.wasm.WasmAotCompiler;
import org.babblelang.backend.wasm.WasmCompiler;
import org.babblelang.backend.wasm.WasmModule;
import org.babblelang.backend.wasm.WasmProgramLinker;
import org.babblelang.compiler.BabbleCompiler;
import org.babblelang.engine.BabbleScriptEngine;
import org.babblelang.engine.BabbleScriptEngineFactory;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies {@code BIP104-I1} ({@code BIP025} §6.2) {@code -target wasm-js} host export wrappers
 * ({@code string}/{@code string?}, {@code array of byte}/{@code (array of byte)?}, {@code bool},
 * and {@code : void}) and the generated {@code instance.babble} JS/Uint8Array facade, while
 * ensuring {@code -target wasm-bare} exports remain strictly scalar.
 */
public class WasmHostExportsTestCase {

    private static final String EXPORT_MODULE_SRC =
            """
            var counter: int = 10

            export def addCounter = fn io (delta: int): void -> (
                counter += delta
            )

            export def readCounter = fn volatile (): int -> (counter)

            export def isPositive = fn (n: int): bool -> (n > 0)

            export def greet = fn (name: string, excited: bool): string -> (
                "Hello, " + name + (if excited then ("!") else ("."))
            )

            export def maybeEcho = fn (s: string?): string? -> (
                if s == null then (null) else ("[" + s + "]")
            )

            export def xorBytes = fn (data: array of byte, mask: int): mut unique array of byte -> (
                def n = data.size()
                def out = array of byte (n)
                for i in 0..<n do (
                    out.at(i) = byte.wrap(data.getU8(i) ^ (mask & 0xFF))
                )
                out
            )

            export def maybeHeadTail = fn (data: (array of byte)?): (array of byte)? -> (
                if data == null then (
                    null
                ) else if data.size() == 0 then (
                    array of byte (0)
                ) else (
                    def out = array of byte (2)
                    out.at(0) = data.at(0)
                    out.at(1) = data.at(data.size() - 1)
                    out
                )
            )

            export def failWith = fn (tag: string): string -> (
                throw exception("boom:" + tag)
            )
            """;

    @Test
    public void wasmBareKeepsOnlyScalarExports() throws Exception {
        String bareSrc =
                """
                export def readTen = fn (): int -> (10)
                export def isPositive = fn (n: int): bool -> (n > 0)
                export def greet = fn (name: string): string -> ("Hello, " + name)
                export def noop = fn (): void -> ()
                export def idBytes = fn (data: array of byte): array of byte -> (data)
                """;
        BabbleScriptEngine engine =
                (BabbleScriptEngine) BabbleScriptEngineFactory.INSTANCE.getScriptEngine();
        engine.put(BabbleCompiler.OPT_LEVEL, 2);
        var mods =
                engine.compileSourceToHir(bareSrc, "exports_bare.ba", CompilationTarget.WASM_BARE);
        var inputs =
                mods.stream()
                        .map(m ->
                                new WasmProgramLinker.ModuleInput(
                                        m.id().key(),
                                        m.id().displayName(),
                                        m.hir(),
                                        m.staticImportKeys()))
                        .toList();
        WasmCompiler.CompileResult res =
                WasmCompiler.compile(
                        inputs,
                        new WasmCompiler.Options(
                                CompilationTarget.WASM_BARE,
                                true,
                                true,
                                false,
                                false,
                                false,
                                true,
                                2),
                        "exports_bare.wasm");
        Assertions.assertTrue(res.ok(), "Expected portable wasm-bare compile");
        Set<String> exportedNames =
                res.module().exports().stream()
                        .map(WasmModule.ExportDef::name)
                        .collect(Collectors.toSet());
        Assertions.assertTrue(exportedNames.contains("readTen"));
        Assertions.assertTrue(exportedNames.contains("isPositive"));
        Assertions.assertFalse(exportedNames.contains("greet"));
        Assertions.assertFalse(exportedNames.contains("idBytes"));
        Assertions.assertFalse(exportedNames.contains("noop"));
    }

    @Test
    public void wasmJsExportsStringsBytesBoolsVoidAndErrorsAtO1AndO2(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable(), "Node.js 24+ required");
        Path srcFile = tmp.resolve("exports_js.ba");
        Files.writeString(srcFile, EXPORT_MODULE_SRC, StandardCharsets.UTF_8);

        for (int opt : new int[] {1, 2}) {
            Path outWasm = tmp.resolve("exports_O" + opt + ".wasm");
            Path outMjs = tmp.resolve("exports_O" + opt + ".mjs");
            WasmAotCompiler.compile(
                    srcFile,
                    tmp,
                    outWasm,
                    CompilationTarget.WASM_JS,
                    new SimpleScriptContext(),
                    opt,
                    true,
                    true,
                    false,
                    null,
                    null);
            Assertions.assertTrue(Files.isRegularFile(outWasm));
            Assertions.assertTrue(Files.isRegularFile(outMjs));

            String runnerJs =
                    """
                    import assert from 'node:assert/strict';
                    import fs from 'node:fs';
                    import { pathToFileURL } from 'node:url';

                    const [mjsPath, wasmPath] = process.argv.slice(2);
                    const mod = await import(pathToFileURL(mjsPath).href);
                    const bytes = fs.readFileSync(wasmPath);

                    // 1. Lazy start via instantiateBabble + instance.babble
                    const lazyInst = await mod.instantiateBabble(bytes);
                    assert.equal(lazyInst.babble.readCounter(), 10);
                    assert.equal(lazyInst.babble.addCounter(7), undefined);
                    assert.equal(lazyInst.babble.readCounter(), 17);
                    assert.equal(lazyInst.babble.isPositive(5), true);
                    assert.equal(lazyInst.babble.isPositive(-3), false);

                    // 2. String & nullable string exports (both facade and raw externref export)
                    const inst = await mod.runBabble();
                    assert.equal(inst.babble.greet('Ada 🚀', true), 'Hello, Ada 🚀!');
                    assert.equal(inst.babble.greet('Grace', false), 'Hello, Grace.');
                    assert.equal(inst.exports.greet('Raw', 1), 'Hello, Raw!');
                    assert.equal(inst.babble.maybeEcho(null), null);
                    assert.equal(inst.babble.maybeEcho('ok'), '[ok]');

                    // 3. Byte array & nullable byte array exports (empty, small, and 10 KB)
                    const emptyXor = inst.babble.xorBytes(new Uint8Array(0), 0x5a);
                    assert.ok(emptyXor instanceof Uint8Array);
                    assert.equal(emptyXor.byteLength, 0);

                    const sample = new Uint8Array([0x00, 0x5a, 0xff, 0x12]);
                    const xored = inst.babble.xorBytes(sample, 0x5a);
                    assert.deepEqual(Array.from(xored), [0x5a, 0x00, 0xa5, 0x48]);

                    const big = new Uint8Array(10000);
                    for (let i = 0; i < big.length; i++) big[i] = i & 0xff;
                    const bigRt = inst.babble.xorBytes(inst.babble.xorBytes(big, 0xa7), 0xa7);
                    assert.equal(Buffer.compare(Buffer.from(big), Buffer.from(bigRt)), 0);

                    assert.equal(inst.babble.maybeHeadTail(null), null);
                    assert.deepEqual(Array.from(inst.babble.maybeHeadTail(new Uint8Array(0))), []);
                    assert.deepEqual(
                      Array.from(inst.babble.maybeHeadTail(new Uint8Array([9, 8, 7]))),
                      [9, 7],
                    );

                    // 4. Null rejection on non-nullable parameters & formatted Babble exception propagation
                    assert.throws(
                      () => inst.babble.greet(null, true),
                      (err) => err && String(err.babbleMessage || err.message).includes('Null argument for non-null parameter: name'),
                    );
                    assert.throws(
                      () => inst.babble.xorBytes(null, 1),
                      (err) => err && String(err.babbleMessage || err.message).includes('Null argument for non-null parameter: data'),
                    );
                    assert.throws(
                      () => inst.babble.failWith('bad-input'),
                      (err) => err && err.babbleMessage === 'boom:bad-input',
                    );
                    """;
            Path runnerFile = tmp.resolve("run_O" + opt + ".mjs");
            Files.writeString(runnerFile, runnerJs, StandardCharsets.UTF_8);
            Process p =
                    new ProcessBuilder(
                                    "node",
                                    runnerFile.toString(),
                                    outMjs.toString(),
                                    outWasm.toString())
                            .redirectErrorStream(true)
                            .start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            int code = p.waitFor();
            Assertions.assertEquals(
                    0, code, "Node wasm-js host exports test failed at -O" + opt + ":\n" + output);
        }
    }

    @Test
    public void wasmImportCallSurvivesInlinedLoopArgumentAtO1AndO2(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeTrue(NodeWasmRunner.isNodeAvailable(), "Node.js 24+ required");
        String src =
                """
                axiom wasm.host.emitJson: fn io (payload: string): void

                def joinItems = fn (xs: list of string): string -> (
                    var acc = ""
                    for x in xs do (acc += x + ";")
                    acc
                )

                export def flushItems = fn io (): void -> (
                    wasm.host.emitJson(joinItems(list("a", "b", "c")))
                )
                """;
        Path srcFile = tmp.resolve("import_inline_loop.ba");
        Files.writeString(srcFile, src, StandardCharsets.UTF_8);

        for (int opt : new int[] {1, 2}) {
            Path outWasm = tmp.resolve("import_loop_O" + opt + ".wasm");
            Path outMjs = tmp.resolve("import_loop_O" + opt + ".mjs");
            WasmAotCompiler.compile(
                    srcFile,
                    tmp,
                    outWasm,
                    CompilationTarget.WASM_JS,
                    new SimpleScriptContext(),
                    opt,
                    true,
                    true,
                    false,
                    null,
                    null);
            String runnerJs =
                    """
                    import assert from 'node:assert/strict';
                    import fs from 'node:fs';
                    import { pathToFileURL } from 'node:url';

                    const [mjsPath, wasmPath] = process.argv.slice(2);
                    const mod = await import(pathToFileURL(mjsPath).href);
                    const bytes = fs.readFileSync(wasmPath);
                    const seen = [];
                    const inst = await mod.instantiateBabble(bytes, {
                      host: { host: { emitJson: (s) => seen.push(String(s)) } },
                    });
                    inst.babble.flushItems();
                    assert.deepEqual(seen, ['a;b;c;']);
                    """;
            Path runnerFile = tmp.resolve("run_import_loop_O" + opt + ".mjs");
            Files.writeString(runnerFile, runnerJs, StandardCharsets.UTF_8);
            Process p =
                    new ProcessBuilder(
                                    "node",
                                    runnerFile.toString(),
                                    outMjs.toString(),
                                    outWasm.toString())
                            .redirectErrorStream(true)
                            .start();
            String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            Assertions.assertEquals(
                    0,
                    p.waitFor(),
                    "Inlined loop argument in wasm import call failed at -O"
                            + opt
                            + ":\n"
                            + output);
        }
    }
}
