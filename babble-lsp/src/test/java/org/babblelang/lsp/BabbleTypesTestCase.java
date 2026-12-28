package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Verifies pure-Babble {@code babble/types/} Hierarchy-1 type checking, {@code BIP066} hygiene
 * warnings, and Tier-2 hover in oracle-free mode ({@code BIP086-I10}, {@code BIP035-I6}).
 */
class BabbleTypesTestCase {

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> openAndGetDiagnostics(
            BabbleLspHost host, String uri, String text) throws Exception {
        String openReq =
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
                                                text))));
        host.handleLspMessage(openReq);
        List<String> notes = host.drainNotifications();
        for (String n : notes) {
            Map<String, Object> m = JSON.std.mapFrom(n);
            if ("textDocument/publishDiagnostics".equals(m.get("method"))) {
                Map<String, Object> params = (Map<String, Object>) m.get("params");
                return (List<Map<String, Object>>) params.get("diagnostics");
            }
        }
        return List.of();
    }

    @Test
    void reportsHierarchy1TypeErrorsAndBip066WarningsWithoutOracle(@TempDir Path tmp)
            throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, true);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                """);

        String uri = tmp.resolve("bad.ba").toUri().toString();
        String src =
                """
                def x: int = "wrong"
                def y = 1 << 40
                def f = fn (): int -> (
                    def unused = 5
                    if x == x then (1) else (1)
                )
                """;
        List<Map<String, Object>> diags = openAndGetDiagnostics(host, uri, src);
        List<String> codes = diags.stream().map(d -> String.valueOf(d.get("code"))).toList();
        assertTrue(codes.contains("E0201"), "Expected E0201 type mismatch, got: " + codes);
        assertTrue(codes.contains("E0237"), "Expected E0237 shift out of range, got: " + codes);
        assertTrue(
                codes.contains("W0013") || codes.contains("W0014"),
                "Expected BIP066 hygiene warning (W0013/W0014), got: " + codes);
    }

    @Test
    void rejectsReadingPrivateRecordFieldInPatternWithoutOracle(@TempDir Path tmp)
            throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, true);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                """);

        String src =
                """
                def Acc = record (id: int, private _pin: int) ()
                def a = Acc(7, 42)
                def Acc(%1$s) = a
                print(x)
                print(match a case is Acc(%2$s) then (y) else (0))
                """;
        String goodUri = tmp.resolve("good.ba").toUri().toString();
        List<Map<String, Object>> good =
                openAndGetDiagnostics(host, goodUri, src.formatted("x, _", "def y, def _"));
        assertEquals(
                List.of(),
                good.stream().filter(d -> "E0211".equals(d.get("code"))).toList(),
                "Expected _ to skip the private field, got: " + good);
        String badUri = tmp.resolve("bad.ba").toUri().toString();
        List<Map<String, Object>> bad =
                openAndGetDiagnostics(host, badUri, src.formatted("_, x", "_pin: def y, ..."));
        assertEquals(
                2,
                bad.stream().filter(d -> "E0211".equals(d.get("code"))).count(),
                "Expected both patterns to be rejected, got: " + bad);
    }

    @Test
    void checksEntrySetValueArgumentWithoutOracle(@TempDir Path tmp) throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, true);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                """);

        String src =
                """
                def m = map of (string, int) (entry("a", 1))
                for e in m.entrySet() do (
                    def old: int = e.setValue(%s)
                    print(old)
                )
                """;
        String goodUri = tmp.resolve("good.ba").toUri().toString();
        List<Map<String, Object>> good = openAndGetDiagnostics(host, goodUri, src.formatted("2"));
        assertEquals(List.of(), good);
        String badUri = tmp.resolve("bad.ba").toUri().toString();
        List<Map<String, Object>> bad = openAndGetDiagnostics(host, badUri, src.formatted("\"x\""));
        assertEquals(
                List.of("E0201"),
                bad.stream().map(d -> String.valueOf(d.get("code"))).toList(),
                "Expected one argument type error, got: " + bad);
    }

    @Test
    @SuppressWarnings("unchecked")
    void tier2HoverShowsInferredTypeWithoutOracle(@TempDir Path tmp) throws Exception {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost host = new BabbleLspHost(layout, false, true);
        host.handleLspMessage(
                """
                {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"capabilities":{}}}
                """);

        String uri = tmp.resolve("hover.ba").toUri().toString();
        String src =
                """
                def doubled = 21 + 21
                def res = doubled
                """;
        openAndGetDiagnostics(host, uri, src);
        String hoverResp =
                host.handleLspMessage(
                        JSON.std.asString(
                                Map.of(
                                        "jsonrpc",
                                        "2.0",
                                        "id",
                                        2,
                                        "method",
                                        "textDocument/hover",
                                        "params",
                                        Map.of(
                                                "textDocument",
                                                Map.of("uri", uri),
                                                "position",
                                                Map.of("line", 1, "character", 12)))));
        Map<String, Object> parsed = JSON.std.mapFrom(hoverResp);
        Map<String, Object> result = (Map<String, Object>) parsed.get("result");
        Map<String, Object> contents = (Map<String, Object>) result.get("contents");
        String value = String.valueOf(contents.get("value"));
        assertTrue(value.contains("int"), "Expected inferred 'int' in hover, got: " + value);
    }
}
