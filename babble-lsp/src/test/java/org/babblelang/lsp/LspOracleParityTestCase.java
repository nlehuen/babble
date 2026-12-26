package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Asserts diagnostic parity between the portable {@code babble/types/} checker ({@code
 * oracle=false}) and the authoritative {@code BabbleCoreOracle} ({@code oracle=true}) ({@code
 * BIP095-D7}, {@code BIP095-D8}).
 */
class LspOracleParityTestCase {

    @TempDir Path tmp;

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> diagnosticsFor(String name, String source, boolean oracle)
            throws Exception {
        Path file = tmp.resolve(name);
        Files.writeString(file, source);
        String uri = file.toUri().toString();
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        try (BabbleLspHost host = new BabbleLspHost(layout, oracle, true)) {
            host.handleLspMessage(
                    """
                    {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                    """);
            host.handleLspMessage(
                    JSON.std.asString(
                            Map.of(
                                    "jsonrpc",
                                    "2.0",
                                    "method",
                                    "textDocument/didOpen",
                                    "params",
                                    Map.of(
                                            "textDocument",
                                            Map.of(
                                                    "uri",
                                                    uri,
                                                    "languageId",
                                                    "babble",
                                                    "version",
                                                    1,
                                                    "text",
                                                    source)))));
            if (oracle) {
                host.drainNotifications();
                host.mergeOracleDiagnosticsJson(uri, 1, host.oracle().analyzeDocumentJson(uri));
            }
            List<Map<String, Object>> last = List.of();
            for (String note : host.drainNotifications()) {
                Map<String, Object> m = JSON.std.mapFrom(note);
                if ("textDocument/publishDiagnostics".equals(m.get("method"))) {
                    Map<String, Object> params = (Map<String, Object>) m.get("params");
                    if (uri.equals(params.get("uri"))) {
                        last = (List<Map<String, Object>>) params.get("diagnostics");
                    }
                }
            }
            return last;
        }
    }

    private static List<String> signatures(List<Map<String, Object>> diags) {
        return diags.stream()
                .map(d -> d.get("code") + ":" + d.get("severity") + ":" + d.get("message"))
                .sorted()
                .toList();
    }

    @Test
    void exactDiagnosticParityOnCoreStaticErrors() throws Exception {
        Map<String, String> cases =
                Map.of(
                        "undef.ba",
                        "def alpha = 1\ndef y = alphb\n",
                        "unknown_type.ba",
                        "def x: Strng = 1\n",
                        "immutable_assign.ba",
                        "def x = 1\nx = 2\n",
                        "not_callable.ba",
                        "def x = 1\nx()\n",
                        "private_outside.ba",
                        "private def x = 1\n",
                        "export_nested.ba",
                        "def f = fn (): void -> (\n    export def x = 1\n)\n");
        for (var entry : cases.entrySet()) {
            List<String> portable =
                    signatures(diagnosticsFor(entry.getKey(), entry.getValue(), false));
            List<String> oracle =
                    signatures(diagnosticsFor(entry.getKey(), entry.getValue(), true));
            assertEquals(
                    oracle,
                    portable,
                    "Mismatch between portable checker and BabbleCoreOracle on " + entry.getKey());
        }
    }
}
