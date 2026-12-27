package org.babblelang.lsp;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.jr.ob.JSON;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies that the LSP resolves {@code recurse} as the enclosing function across hover,
 * signatureHelp, completion, go-to-definition, references, documentHighlight, rename, call
 * hierarchy, nested functions, overload arms, anonymous functions, and invalid contexts.
 */
class LspRecurseTestCase {

    @TempDir Path tmp;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hoverOnRecurseMatchesCurrentFunction(boolean oracle) throws Exception {
        String text =
                """
                # Counter interface.
                export def Counter = interface (
                    # Counts down to zero.
                    def down: fn (
                        # Remaining steps.
                        n: int,
                        # Running total.
                        acc: int = ...
                    ): int # Final total.
                )

                export def Impl = class () implements Counter (
                    def down = fn (n: int, acc: int = 0): int -> (
                        if n <= 0 then (acc) else (recurse(n - 1, acc + n))
                    )
                )

                # Computes factorial.
                export def fact = fn (
                    # Non-negative input.
                    n: int,
                    acc: int = 1 # Running product.
                ): int -> ( # Factorial of n.
                    if n <= 1 then (acc) else (recurse(n - 1, acc: acc * n))
                )

                def inferred = fn (n: int, acc: int = 0) -> (
                    if n <= 0 then (acc) else (recurse(n - 1, acc + n))
                )

                def f1 = fact(5)
                def f2 = inferred(5)
                def impl = Impl()
                def d1 = impl.down(5)
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            open(host, "main.ba", text);

            // Named function: hover on `recurse` matches hover on `fact(5)` verbatim
            String hoverFact = hoverMarkdown(host, "main.ba", text, text.indexOf("fact(5)") + 1);
            String hoverRecurse =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("recurse(n - 1, acc:") + 2);
            assertNotNull(hoverFact);
            assertEquals(hoverFact, hoverRecurse, "Hover on recurse should match hover on fact");
            assertTrue(hoverRecurse.contains("Computes factorial."), hoverRecurse);
            assertTrue(hoverRecurse.contains("`n`: Non-negative input."), hoverRecurse);
            assertTrue(hoverRecurse.contains("`acc`: Running product."), hoverRecurse);
            assertTrue(hoverRecurse.contains("**Returns:** Factorial of n."), hoverRecurse);

            // Inferred return type function: hover on `recurse` matches hover on `inferred(5)`
            String hoverInf = hoverMarkdown(host, "main.ba", text, text.indexOf("inferred(5)") + 1);
            String hoverInfRec =
                    hoverMarkdown(
                            host, "main.ba", text, text.lastIndexOf("recurse(n - 1, acc + n)") + 2);
            assertNotNull(hoverInf);
            assertEquals(hoverInf, hoverInfRec);

            // Class method inheriting interface docs: hover on `recurse` inherits docs from Counter
            String hoverDownRec =
                    hoverMarkdown(
                            host, "main.ba", text, text.indexOf("recurse(n - 1, acc + n)") + 2);
            assertNotNull(hoverDownRec);
            assertTrue(hoverDownRec.contains("fn down("), hoverDownRec);
            assertTrue(hoverDownRec.contains("Counts down to zero."), hoverDownRec);
            assertTrue(hoverDownRec.contains("`n`: Remaining steps."), hoverDownRec);
            assertTrue(hoverDownRec.contains("`acc`: Running total."), hoverDownRec);
            assertTrue(hoverDownRec.contains("**Returns:** Final total."), hoverDownRec);

            // Named argument label on `recurse(n - 1, acc: acc * n)` shows param doc
            String hoverAccLabel =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("acc: acc * n") + 1);
            assertNotNull(hoverAccLabel);
            assertTrue(hoverAccLabel.contains("param acc: int"), hoverAccLabel);
            assertTrue(hoverAccLabel.contains("Running product."), hoverAccLabel);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void signatureHelpAndCompletionsOnRecurseMatchCurrentFunction(boolean oracle) throws Exception {
        String text =
                """
                # Repeats a string.
                export def rep = fn (
                    # Count left.
                    n: int,
                    # Current text.
                    buf: string = ""
                ): string -> ( # Repeated string.
                    if n <= 0 then (buf) else (recurse(n - 1, buf + "a"))
                )

                def walk of T = fn (x: T, depth: int): T -> (
                    if depth <= 0 then (x) else (recurse of T (x, depth - 1))
                )

                def r0 = rep(3, "")
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            open(host, "main.ba", text);

            // SignatureHelp on `recurse(n - 1, |buf + "a")` matches `rep(3, |"")`
            Map<String, Object> repSig =
                    signatureHelpAt(host, "main.ba", text, text.indexOf("rep(3, \"\")") + 7);
            Map<String, Object> recSig =
                    signatureHelpAt(host, "main.ba", text, text.indexOf("recurse(n - 1, buf") + 15);
            assertNotNull(repSig);
            assertEquals(repSig, recSig, "signatureHelp on recurse should match rep");
            assertEquals(1, recSig.get("activeParameter"));
            List<Map<String, Object>> sigs = listOfMaps(recSig.get("signatures"));
            assertEquals(1, sigs.size());
            assertTrue(
                    String.valueOf(mapOf(sigs.get(0).get("documentation")).get("value"))
                            .contains("Repeats a string."));
            List<Map<String, Object>> params = listOfMaps(sigs.get(0).get("parameters"));
            assertEquals("buf: string", params.get(1).get("label"));
            assertTrue(
                    String.valueOf(mapOf(params.get(1).get("documentation")).get("value"))
                            .contains("Current text."));

            // Generic `recurse of T (x, |depth - 1)` signatureHelp
            Map<String, Object> genSig =
                    signatureHelpAt(
                            host, "main.ba", text, text.indexOf("recurse of T (x, depth") + 17);
            assertNotNull(genSig);
            assertEquals(1, genSig.get("activeParameter"));
            List<Map<String, Object>> genParams =
                    listOfMaps(listOfMaps(genSig.get("signatures")).get(0).get("parameters"));
            assertEquals("depth: int", genParams.get(1).get("label"));

            // Unfinished call while typing: `recurse(n - 1, |` and `recurse (|`
            String typingSrc =
                    """
                    # Repeats a string.
                    def rep = fn (n: int, buf: string = ""): string -> (
                        if n <= 0 then (buf) else (recurse(n - 1,
                    """;
            write("typing.ba", typingSrc);
            open(host, "typing.ba", typingSrc);
            Map<String, Object> unfinishedSig =
                    signatureHelpAt(host, "typing.ba", typingSrc, typingSrc.length() - 1);
            assertNotNull(unfinishedSig, "Expected signatureHelp on unfinished recurse(");
            assertEquals(1, unfinishedSig.get("activeParameter"));

            String spacedSrc =
                    """
                    def rep = fn (n: int, buf: string = ""): string -> (
                        if n <= 0 then (buf) else (recurse (n - 1, buf))
                    )
                    """;
            write("spaced.ba", spacedSrc);
            open(host, "spaced.ba", spacedSrc);
            Map<String, Object> spacedSig =
                    signatureHelpAt(
                            host, "spaced.ba", spacedSrc, spacedSrc.indexOf("recurse (n - 1,") + 9);
            assertNotNull(spacedSig, "Expected signatureHelp on spaced recurse (");
            assertEquals(0, spacedSig.get("activeParameter"));

            // Completion of `rec|` inside function offers `recurse` with signature & doc
            String compSrc =
                    """
                    # Repeats a string.
                    def rep = fn (n: int, buf: string = ""): string -> (
                        rec
                    )
                    """;
            write("comp.ba", compSrc);
            open(host, "comp.ba", compSrc);
            List<Map<String, Object>> compItems =
                    completionsAt(host, "comp.ba", compSrc, compSrc.indexOf("rec") + 3);
            Map<String, Object> recItem = findItem(compItems, "recurse");
            assertNotNull(recItem, "Expected recurse in completions: " + compItems);
            assertTrue(String.valueOf(recItem.get("detail")).contains("fn rep("));
            assertTrue(docValueOf(recItem).contains("Repeats a string."));

            // Member completion on return value of `recurse(n - 1).|`
            String dotSrc =
                    """
                    def rep = fn (n: int): string -> (
                        if n <= 0 then ("a") else (recurse(n - 1).)
                    )
                    """;
            write("dot.ba", dotSrc);
            open(host, "dot.ba", dotSrc);
            List<Map<String, Object>> dotItems =
                    completionsAt(host, "dot.ba", dotSrc, dotSrc.indexOf("recurse(n - 1).") + 15);
            assertNotNull(findItem(dotItems, "length"), "Expected string.length: " + dotItems);
            assertNotNull(findItem(dotItems, "trim"), "Expected string.trim: " + dotItems);
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void definitionReferencesHighlightRenameAndCallHierarchy(boolean oracle) throws Exception {
        String text =
                """
                def fact = fn (n: int, acc: int = 1): int -> (
                    if n <= 1 then (acc) else (recurse(n - 1, acc: acc * n))
                )
                def out = fact(5)
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            open(host, "main.ba", text);

            int factDeclOff = text.indexOf("fact =");
            int recurseOff = text.indexOf("recurse(");
            int accDeclOff = text.indexOf("acc: int");
            int accLabelOff = text.indexOf("acc: acc * n");

            // Definition on `recurse` jumps to `fact`
            Map<String, Object> defLoc =
                    mapOf(
                            ask(
                                    host,
                                    "textDocument/definition",
                                    at("main.ba", text, recurseOff + 2)));
            assertNotNull(defLoc);
            assertEquals(uri("main.ba"), defLoc.get("uri"));
            assertEquals(
                    0,
                    ((Number) mapOf(mapOf(defLoc.get("range")).get("start")).get("line"))
                            .intValue());
            assertEquals(
                    factDeclOff,
                    ((Number) mapOf(mapOf(defLoc.get("range")).get("start")).get("character"))
                            .intValue());

            // Definition on named argument label `acc:` in `recurse(..., acc: ...)` jumps to `acc`
            Map<String, Object> accDefLoc =
                    mapOf(
                            ask(
                                    host,
                                    "textDocument/definition",
                                    at("main.ba", text, accLabelOff + 1)));
            assertNotNull(accDefLoc);
            assertEquals(
                    accDeclOff,
                    ((Number) mapOf(mapOf(accDefLoc.get("range")).get("start")).get("character"))
                            .intValue());

            // References on `recurse` and on `fact` both include decl, `recurse`, and `fact(5)`
            List<Map<String, Object>> refsFromRec =
                    listOfMaps(
                            ask(
                                    host,
                                    "textDocument/references",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri("main.ba")),
                                            "position",
                                            posOf(text, recurseOff + 2),
                                            "context",
                                            Map.of("includeDeclaration", true))));
            List<Map<String, Object>> refsFromFact =
                    listOfMaps(
                            ask(
                                    host,
                                    "textDocument/references",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri("main.ba")),
                                            "position",
                                            posOf(text, factDeclOff + 1),
                                            "context",
                                            Map.of("includeDeclaration", true))));
            assertEquals(3, refsFromRec.size(), "Expected decl + recurse + call: " + refsFromRec);
            assertEquals(refsFromFact, refsFromRec);

            // DocumentHighlight on `recurse` matches `fact`
            List<Map<String, Object>> hlRec =
                    listOfMaps(
                            ask(
                                    host,
                                    "textDocument/documentHighlight",
                                    at("main.ba", text, recurseOff + 2)));
            List<Map<String, Object>> hlFact =
                    listOfMaps(
                            ask(
                                    host,
                                    "textDocument/documentHighlight",
                                    at("main.ba", text, factDeclOff + 1)));
            assertEquals(3, hlRec.size());
            assertEquals(hlFact, hlRec);

            // prepareRename and rename on `recurse` return null (do not rename keyword)
            assertNull(
                    ask(host, "textDocument/prepareRename", at("main.ba", text, recurseOff + 2)));
            assertNull(
                    ask(
                            host,
                            "textDocument/rename",
                            Map.of(
                                    "textDocument",
                                    Map.of("uri", uri("main.ba")),
                                    "position",
                                    posOf(text, recurseOff + 2),
                                    "newName",
                                    "other")));

            // Renaming `fact` to `n` (which is a parameter name inside `fact`) succeeds and leaves
            // `recurse` untouched
            Map<String, Object> renameFact =
                    mapOf(
                            ask(
                                    host,
                                    "textDocument/rename",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri("main.ba")),
                                            "position",
                                            posOf(text, factDeclOff + 1),
                                            "newName",
                                            "n")));
            assertNotNull(renameFact);
            List<Map<String, Object>> factEdits =
                    listOfMaps(mapOf(renameFact.get("changes")).get(uri("main.ba")));
            assertEquals(
                    2,
                    factEdits.size(),
                    "Should rename decl and fact(5), NOT recurse: " + factEdits);

            // Renaming parameter `acc` renames decl, body use, AND `acc:` label in `recurse(...)`
            Map<String, Object> renameAcc =
                    mapOf(
                            ask(
                                    host,
                                    "textDocument/rename",
                                    Map.of(
                                            "textDocument",
                                            Map.of("uri", uri("main.ba")),
                                            "position",
                                            posOf(text, accDeclOff + 1),
                                            "newName",
                                            "prod")));
            assertNotNull(renameAcc);
            List<Map<String, Object>> accEdits =
                    listOfMaps(mapOf(renameAcc.get("changes")).get(uri("main.ba")));
            assertEquals(4, accEdits.size(), "Expected decl + 2 uses + label: " + accEdits);

            // Call hierarchy: prepareCallHierarchy on `recurse` returns `fact`, and incoming /
            // outgoing calls both include `fact`
            List<Map<String, Object>> prep =
                    listOfMaps(
                            ask(
                                    host,
                                    "textDocument/prepareCallHierarchy",
                                    at("main.ba", text, recurseOff + 2)));
            assertEquals(1, prep.size());
            assertEquals("fact", prep.get(0).get("name"));

            List<Map<String, Object>> incoming =
                    listOfMaps(
                            ask(host, "callHierarchy/incomingCalls", Map.of("item", prep.get(0))));
            assertEquals(1, incoming.size(), "Expected recursive incoming call: " + incoming);
            assertEquals("fact", mapOf(incoming.get(0).get("from")).get("name"));

            List<Map<String, Object>> outgoing =
                    listOfMaps(
                            ask(host, "callHierarchy/outgoingCalls", Map.of("item", prep.get(0))));
            assertEquals(1, outgoing.size(), "Expected recursive outgoing call: " + outgoing);
            assertEquals("fact", mapOf(outgoing.get(0).get("to")).get("name"));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void nestedOverloadAnonymousInitAndMemberNamedRecurse(boolean oracle) throws Exception {
        String text =
                """
                # Outer function.
                def outer = fn (a: int): int -> (
                    # Inner helper.
                    def inner = fn (b: string): string -> (
                        if b.length() == 0 then ("") else (recurse(b))
                    )
                    def run = fn (cb: fn (int): int): int -> (cb(a))
                    def r = run(fn (k: int): int -> (if k <= 0 then (0) else (recurse(k - 1))))
                    if a <= 0 then (r + inner("x").length()) else (recurse(a - 1))
                )

                # Multi-typed formatter.
                def fmt = overload (
                    # Integer arm.
                    fn (
                        # Step count.
                        n: int,
                        # Prefix.
                        p: string = ""
                    ): string -> (
                        if n <= 0 then (p) else (recurse(n - 1, p: p + "."))
                    ),
                    # Boolean arm.
                    fn (flag: bool): string -> (if flag then ("y") else ("n"))
                )

                def Box = class () (
                    # Member literally named recurse.
                    def recurse = fn (x: int): int -> (x + 1)
                    def useMember = fn (y: int): int -> (this.recurse(y))
                )
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            open(host, "main.ba", text);

            // 1. Nested `inner`: `recurse(b)` resolves to `inner`, NOT `outer`
            String hoverInner =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("recurse(b)") + 2);
            assertNotNull(hoverInner);
            assertTrue(hoverInner.contains("fn inner(b: string): string"), hoverInner);
            assertTrue(hoverInner.contains("Inner helper."), hoverInner);
            assertFalse(hoverInner.contains("Outer function."), hoverInner);

            // 2. Outer `recurse(a - 1)` resolves to `outer`
            String hoverOuter =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("recurse(a - 1)") + 2);
            assertNotNull(hoverOuter);
            assertTrue(hoverOuter.contains("fn outer(a: int): int"), hoverOuter);
            assertTrue(hoverOuter.contains("Outer function."), hoverOuter);

            // 3. Anonymous `fn (k: int): int -> (... recurse(k - 1))`: does NOT resolve to `outer`
            int anonRecOff = text.indexOf("recurse(k - 1)");
            String hoverAnon = hoverMarkdown(host, "main.ba", text, anonRecOff + 2);
            assertNotNull(hoverAnon);
            assertTrue(hoverAnon.contains("k: int"), hoverAnon);
            assertFalse(hoverAnon.contains("Outer function."), hoverAnon);
            Map<String, Object> anonSig = signatureHelpAt(host, "main.ba", text, anonRecOff + 9);
            assertNotNull(anonSig);
            List<Map<String, Object>> anonParams =
                    listOfMaps(listOfMaps(anonSig.get("signatures")).get(0).get("parameters"));
            assertEquals("k: int", anonParams.get(0).get("label"));
            Map<String, Object> anonDef =
                    mapOf(
                            ask(
                                    host,
                                    "textDocument/definition",
                                    at("main.ba", text, anonRecOff + 2)));
            assertNotNull(anonDef);
            int anonFnLine =
                    ((Number) mapOf(mapOf(anonDef.get("range")).get("start")).get("line"))
                            .intValue();
            assertEquals(posOf(text, text.indexOf("fn (k: int)")).get("line"), anonFnLine);

            // 4. Overload arm 0: `recurse` resolves ONLY to arm 0 (not arm 1!)
            int ovRecOff = text.indexOf("recurse(n - 1, p:");
            String hoverOv = hoverMarkdown(host, "main.ba", text, ovRecOff + 2);
            assertNotNull(hoverOv);
            assertTrue(hoverOv.contains("Integer arm."), hoverOv);
            assertTrue(hoverOv.contains("`n`: Step count."), hoverOv);
            assertTrue(hoverOv.contains("`p`: Prefix."), hoverOv);
            assertFalse(hoverOv.contains("Boolean arm."), hoverOv);

            Map<String, Object> ovSig = signatureHelpAt(host, "main.ba", text, ovRecOff + 15);
            assertNotNull(ovSig);
            List<Map<String, Object>> ovSigs = listOfMaps(ovSig.get("signatures"));
            assertEquals(1, ovSigs.size(), "Expected only arm 0 signature: " + ovSigs);
            assertEquals(1, ovSig.get("activeParameter"));

            String hoverOvLabel =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("p: p + \".\"") + 1);
            assertNotNull(hoverOvLabel);
            assertTrue(hoverOvLabel.contains("Prefix."), hoverOvLabel);

            // 5. Member literally named `recurse` resolves to `Box.recurse`, NOT `useMember`
            String hoverMember =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("this.recurse(y)") + 6);
            assertNotNull(hoverMember);
            assertTrue(hoverMember.contains("Member literally named recurse."), hoverMember);
            assertFalse(hoverMember.contains("useMember"), hoverMember);

            // 6. Invalid contexts: `init` inside a function and top-level do NOT resolve `recurse`
            String invalidSrc =
                    """
                    def outer = fn (a: int): int -> (
                        def C = class () (
                            init (
                                recurse(1)
                            )
                        )
                        a
                    )
                    def top = recurse(1)
                    """;
            write("invalid.ba", invalidSrc);
            open(host, "invalid.ba", invalidSrc);
            int initRecOff = invalidSrc.indexOf("recurse(1)");
            int topRecOff = invalidSrc.lastIndexOf("recurse(1)");
            assertNull(hoverMarkdown(host, "invalid.ba", invalidSrc, initRecOff + 2));
            assertNull(
                    ask(
                            host,
                            "textDocument/definition",
                            at("invalid.ba", invalidSrc, initRecOff + 2)));
            assertNull(signatureHelpAt(host, "invalid.ba", invalidSrc, initRecOff + 8));
            assertNull(hoverMarkdown(host, "invalid.ba", invalidSrc, topRecOff + 2));
            assertNull(
                    ask(
                            host,
                            "textDocument/definition",
                            at("invalid.ba", invalidSrc, topRecOff + 2)));
            assertNull(signatureHelpAt(host, "invalid.ba", invalidSrc, topRecOff + 8));
            List<Map<String, Object>> initComp =
                    completionsAt(host, "invalid.ba", invalidSrc, initRecOff + 3);
            assertNull(
                    findItem(initComp, "recurse"),
                    "recurse must not be offered inside init: " + initComp);
        }
    }

    // --- Helpers ---

    private void write(String rel, String content) throws IOException {
        Path file = tmp.resolve(rel);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private String uri(String rel) {
        return tmp.resolve(rel).toUri().toString();
    }

    private BabbleLspHost host(boolean oracle) throws IOException {
        WorkspaceDiscovery.WorkspaceLayout layout =
                WorkspaceDiscovery.discover(tmp, List.of(), List.of());
        BabbleLspHost h = new BabbleLspHost(layout, oracle, false);
        h.handleLspMessage(
                toJson(
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "id",
                                0,
                                "method",
                                "initialize",
                                "params",
                                Map.of("rootUri", tmp.toUri().toString()))));
        h.drainNotifications();
        return h;
    }

    private void open(BabbleLspHost host, String rel, String content) throws IOException {
        host.handleLspMessage(
                toJson(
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
                                                uri(rel),
                                                "languageId",
                                                "babble",
                                                "version",
                                                1,
                                                "text",
                                                content)))));
        host.drainNotifications();
    }

    private String hoverMarkdown(BabbleLspHost host, String rel, String text, int offset)
            throws IOException {
        Object res = ask(host, "textDocument/hover", at(rel, text, offset));
        if (res == null) {
            return null;
        }
        return String.valueOf(mapOf(mapOf(res).get("contents")).get("value"));
    }

    private Map<String, Object> signatureHelpAt(
            BabbleLspHost host, String rel, String text, int offset) throws IOException {
        Object res = ask(host, "textDocument/signatureHelp", at(rel, text, offset));
        return res == null ? null : mapOf(res);
    }

    private List<Map<String, Object>> completionsAt(
            BabbleLspHost host, String rel, String text, int offset) throws IOException {
        Object res = ask(host, "textDocument/completion", at(rel, text, offset));
        if (res instanceof Map<?, ?> m) {
            return listOfMaps(m.get("items"));
        }
        return listOfMaps(res);
    }

    private Map<String, Object> at(String rel, String text, int offset) {
        return Map.of("textDocument", Map.of("uri", uri(rel)), "position", posOf(text, offset));
    }

    private Object ask(BabbleLspHost host, String method, Map<String, Object> params)
            throws IOException {
        String raw =
                host.handleLspMessage(
                        toJson(
                                Map.of(
                                        "jsonrpc", "2.0", "id", 1, "method", method, "params",
                                        params)));
        Map<String, Object> resp = JSON.std.mapFrom(raw);
        assertNull(resp.get("error"), () -> method + " returned error: " + resp);
        return resp.get("result");
    }

    private static Map<String, Object> posOf(String text, int offset) {
        int line = 0;
        int lineStart = 0;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                lineStart = i + 1;
            }
        }
        return Map.of("line", line, "character", offset - lineStart);
    }

    private static Map<String, Object> findItem(List<Map<String, Object>> items, String label) {
        for (Map<String, Object> it : items) {
            if (label.equals(it.get("label"))) {
                return it;
            }
        }
        return null;
    }

    private static String docValueOf(Map<String, Object> item) {
        Object doc = item.get("documentation");
        if (doc instanceof Map<?, ?> m) {
            return String.valueOf(m.get("value"));
        }
        return doc == null ? "" : String.valueOf(doc);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object o) {
        return o == null ? null : (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object o) {
        if (o == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object el : (List<?>) o) {
            out.add((Map<String, Object>) el);
        }
        return out;
    }

    private static String toJson(Map<String, Object> map) throws IOException {
        return JSON.std.asString(new LinkedHashMap<>(map));
    }
}
