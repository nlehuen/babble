package org.babblelang.runtime.wasm;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Unit tests for Node.js runtime auto-discovery in {@link WasmExecWorker}. */
public class WasmNodeDiscoveryTestCase {

    @Test
    public void semverTupleParsesAndOrdersNodeTags() {
        Assertions.assertArrayEquals(
                new int[] {24, 14, 0}, WasmExecWorker.parseSemverTuple("v24.14.0"));
        Assertions.assertArrayEquals(
                new int[] {22, 9, 1}, WasmExecWorker.parseSemverTuple("V22.9.1-nightly"));
        Assertions.assertArrayEquals(
                new int[] {0, 0, 0}, WasmExecWorker.parseSemverTuple("invalid"));
    }

    @Test
    public void collectFallbackCandidatesSortsNvmVersionsDescending(@TempDir Path tmp)
            throws Exception {
        Assumptions.assumeFalse(
                System.getProperty("os.name", "")
                        .toLowerCase(java.util.Locale.ROOT)
                        .contains("win"));
        Path nvmDir = tmp.resolve(".nvm");
        for (String ver : List.of("v18.20.4", "v24.14.0", "v22.11.0", "v24.2.0")) {
            Path bin = nvmDir.resolve("versions").resolve("node").resolve(ver).resolve("bin");
            Files.createDirectories(bin);
            Path exe = bin.resolve("node");
            Files.writeString(exe, "#!/bin/sh\necho " + ver + "\n", StandardCharsets.UTF_8);
            Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxr-xr-x"));
        }

        List<String> candidates =
                WasmExecWorker.collectFallbackNodeCandidates(tmp, nvmDir.toString(), null, null);
        Assertions.assertTrue(candidates.size() >= 4, "Candidates: " + candidates);
        Assertions.assertTrue(
                candidates.get(0).contains("v24.14.0"), "Expected v24.14.0 first: " + candidates);
        Assertions.assertTrue(
                candidates.get(1).contains("v24.2.0"), "Expected v24.2.0 second: " + candidates);
        Assertions.assertTrue(
                candidates.get(2).contains("v22.11.0"), "Expected v22.11.0 third: " + candidates);
        Assertions.assertTrue(
                candidates.get(3).contains("v18.20.4"), "Expected v18.20.4 fourth: " + candidates);
    }

    @Test
    public void hostNodeOrNvmFallbackResolvesConsistentExecutable() {
        if (!WasmExecWorker.isNodeAvailable()) {
            Assertions.assertEquals(-1, WasmExecWorker.nodeMajorVersion());
            return;
        }
        Assertions.assertTrue(WasmExecWorker.nodeMajorVersion() >= 18);
        String exe = WasmExecWorker.resolveNodeExecutable();
        Assertions.assertNotNull(exe);
        Assertions.assertFalse(exe.isBlank());
    }
}
