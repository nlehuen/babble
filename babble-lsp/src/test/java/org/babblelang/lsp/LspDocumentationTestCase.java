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
import org.babblelang.format.Formatter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Verifies {@code BIP103} comment-driven documentation and {@code @deprecated} semantics across
 * hover, completion, signatureHelp, document/workspace symbols, diagnostics, incremental updates,
 * formatter parity, and MCP.
 */
class LspDocumentationTestCase {

    @TempDir Path tmp;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void hardenedExtractionAvoidsLeakageSkipsDirectivesAndDedentsBlocks(boolean oracle)
            throws Exception {
        String text =
                """
                #!/usr/bin/env babble
                # Leading doc on a.
                def a = 1 # trailing note on a that must NOT leak onto b
                def b = 2

                # Doc above directive.
                #@ keep-sorted:on
                def c = 3
                #@ keep-sorted:off

                #(
                    Block doc first line.

                    - item one
                    - item two
                #)
                def d = 4

                # Leading wins over trailing.
                def e = 5 # trailing ignored when leading exists

                def f = 6; def g = 7 # trailing only for g
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(oracle)) {
            open(host, "main.ba", text);

            String hoverA = hoverMarkdown(host, "main.ba", text, text.indexOf("def a") + 4);
            assertTrue(hoverA.contains("Leading doc on a."), hoverA);
            assertFalse(hoverA.contains("#!/usr/bin/env"), hoverA);
            assertFalse(hoverA.contains("must NOT leak"), hoverA);

            String hoverB = hoverMarkdown(host, "main.ba", text, text.indexOf("def b") + 4);
            assertFalse(
                    hoverB.contains("must NOT leak"), "Trailing comment leaked onto b: " + hoverB);

            String hoverC = hoverMarkdown(host, "main.ba", text, text.indexOf("def c") + 4);
            assertTrue(hoverC.contains("Doc above directive."), hoverC);
            assertFalse(hoverC.contains("#@"), "Directive leaked into doc: " + hoverC);

            String hoverD = hoverMarkdown(host, "main.ba", text, text.indexOf("def d") + 4);
            assertTrue(hoverD.contains("Block doc first line.\n\n- item one\n- item two"), hoverD);

            String hoverE = hoverMarkdown(host, "main.ba", text, text.indexOf("def e") + 4);
            assertTrue(hoverE.contains("Leading wins over trailing."), hoverE);
            assertFalse(hoverE.contains("trailing ignored"), hoverE);

            String hoverF = hoverMarkdown(host, "main.ba", text, text.indexOf("def f") + 4);
            assertFalse(hoverF.contains("trailing only for g"), hoverF);

            String hoverG = hoverMarkdown(host, "main.ba", text, text.indexOf("def g") + 4);
            assertTrue(hoverG.contains("trailing only for g"), hoverG);
        }
    }

    @Test
    void trailingSameLineCommentsAttachToRecordFieldsEnumMembersAndConstants() throws Exception {
        String text =
                """
                # A 2D point.
                export def Point = record (
                    x: double, # Horizontal coordinate.
                    y: double  # Vertical coordinate.
                )

                export def Color = enum (
                    def RED   # Warm primary color.
                    def BLUE  # Cool primary color.
                )

                export def PI: double = 3.14159 # Circle constant.

                def p = Point(1.0, 2.0)
                def px = p.x
                def col = Color.RED
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(false)) {
            open(host, "main.ba", text);

            String hoverPoint = hoverMarkdown(host, "main.ba", text, text.indexOf("Point(") + 1);
            assertTrue(hoverPoint.contains("A 2D point."), hoverPoint);
            assertTrue(hoverPoint.contains("**Parameters:**"), hoverPoint);
            assertTrue(hoverPoint.contains("`x`: Horizontal coordinate."), hoverPoint);
            assertTrue(hoverPoint.contains("`y`: Vertical coordinate."), hoverPoint);

            String hoverX = hoverMarkdown(host, "main.ba", text, text.indexOf("p.x") + 2);
            assertTrue(hoverX.contains("Horizontal coordinate."), hoverX);

            String hoverRed = hoverMarkdown(host, "main.ba", text, text.indexOf("Color.RED") + 6);
            assertTrue(hoverRed.contains("Warm primary color."), hoverRed);

            String hoverPi = hoverMarkdown(host, "main.ba", text, text.indexOf("def PI") + 4);
            assertTrue(hoverPi.contains("Circle constant."), hoverPi);
        }
    }

    @Test
    void moduleHeaderDocsShowOnImportHoverAndImportCompletions() throws Exception {
        String geomSrc =
                """
                # Geometry utilities for 2D shapes.
                # Supports rectangles and circles.

                export def unit = 1
                """;
        String noHeaderSrc =
                """
                # Doc strictly for helper, not a module header.
                export def helper = 2
                """;
        String mainSrc =
                """
                def geom = import("geom.ba")
                def nh = import("noheader.ba")
                def x = geom.unit + nh.helper
                def p = import("g")
                def a = ge
                """;
        write("geom.ba", geomSrc);
        write("noheader.ba", noHeaderSrc);
        write("main.ba", mainSrc);

        try (BabbleLspHost host = host(false)) {
            open(host, "main.ba", mainSrc);

            // Hover on import binding `geom`
            String hoverBinding =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("geom.unit") + 1);
            assertTrue(hoverBinding.contains("Geometry utilities for 2D shapes."), hoverBinding);

            // Hover on `import("geom.ba")` string literal
            String hoverSpec =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("geom.ba") + 2);
            assertTrue(hoverSpec.contains("module \"geom.ba\""), hoverSpec);
            assertTrue(hoverSpec.contains("Geometry utilities for 2D shapes."), hoverSpec);

            // File without blank line after first comment has NO module doc
            String hoverNoHeaderSpec =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("noheader.ba") + 2);
            assertFalse(hoverNoHeaderSpec.contains("Doc strictly for helper"), hoverNoHeaderSpec);
            String hoverHelper =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("nh.helper") + 3);
            assertTrue(hoverHelper.contains("Doc strictly for helper"), hoverHelper);

            // Completion inside `import("g")` carries module doc
            List<Map<String, Object>> importItems =
                    completionsAt(host, "main.ba", mainSrc, mainSrc.indexOf("import(\"g\"") + 9);
            Map<String, Object> geomImport = findItem(importItems, "geom.ba");
            assertNotNull(
                    geomImport, "Expected geom.ba in import path completions: " + importItems);
            assertTrue(
                    docValueOf(geomImport).contains("Geometry utilities for 2D shapes."),
                    String.valueOf(geomImport));

            // Auto-import module completion `ge` carries module doc
            List<Map<String, Object>> autoItems =
                    completionsAt(host, "main.ba", mainSrc, mainSrc.indexOf("def a = ge") + 10);
            Map<String, Object> geomAuto = findItem(autoItems, "geom");
            assertNotNull(geomAuto, "Expected geom in completions: " + autoItems);
            assertTrue(
                    docValueOf(geomAuto).contains("Geometry utilities for 2D shapes."),
                    String.valueOf(geomAuto));
        }
    }

    @Test
    void parameterReturnTypeDocsSignatureHelpAndNamedArgLabelHover() throws Exception {
        String text =
                """
                # Computes the area of a rectangle.
                export def area = fn (
                    # Width in meters.
                    width: double,
                    height: double # Height in meters.
                ):
                    # Area in square meters.
                    double -> (
                    width * height
                )

                # Computes perimeter.
                export def perimeter = fn (
                    width: double, # Width.
                    height: double # Height.
                ): double # Perimeter in meters.
                -> (
                    2.0 * (width + height)
                )

                # Multiline header return doc.
                export def diag = fn (
                    w: double, # Width.
                    h: double  # Height.
                ): double -> ( # Diagonal squared.
                    w * w + h * h
                )

                # Inline block return doc.
                export def half = fn (x: double): double #( Half of x. #) -> (x / 2.0)

                def a = area(width: 3.0, height: 4.0)
                def b = perimeter(3.0, 4.0)
                def c = diag(3.0, 4.0)
                def d = half(8.0)
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(false)) {
            open(host, "main.ba", text);

            // Hover on `area` shows synthesized Parameters & Returns
            String hoverArea =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("area(width:") + 1);
            assertTrue(hoverArea.contains("Computes the area of a rectangle."), hoverArea);
            assertTrue(hoverArea.contains("**Parameters:**"), hoverArea);
            assertTrue(hoverArea.contains("`width`: Width in meters."), hoverArea);
            assertTrue(hoverArea.contains("`height`: Height in meters."), hoverArea);
            assertTrue(hoverArea.contains("**Returns:** Area in square meters."), hoverArea);

            // Hover on `perimeter`, `diag`, `half` all pick up their return docs
            String hoverPerim =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("perimeter(3.0") + 1);
            assertTrue(hoverPerim.contains("**Returns:** Perimeter in meters."), hoverPerim);

            String hoverDiag = hoverMarkdown(host, "main.ba", text, text.indexOf("diag(3.0") + 1);
            assertTrue(hoverDiag.contains("**Returns:** Diagonal squared."), hoverDiag);

            String hoverHalf = hoverMarkdown(host, "main.ba", text, text.indexOf("half(8.0") + 1);
            assertTrue(hoverHalf.contains("**Returns:** Half of x."), hoverHalf);

            // Hover on named argument label `width:` shows parameter doc
            String hoverLabel =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("width: 3.0") + 2);
            assertTrue(hoverLabel.contains("Width in meters."), hoverLabel);

            // SignatureHelp emits Markdown MarkupContent for both signature and parameters
            Map<String, Object> sigHelp =
                    signatureHelpAt(host, "main.ba", text, text.indexOf("width: 3.0") + 1);
            assertNotNull(sigHelp);
            List<Map<String, Object>> sigs = listOfMaps(sigHelp.get("signatures"));
            assertEquals(1, sigs.size());
            Map<String, Object> sig0 = sigs.get(0);
            Map<String, Object> sigDoc = mapOf(sig0.get("documentation"));
            assertEquals("markdown", sigDoc.get("kind"));
            String sigDocVal = String.valueOf(sigDoc.get("value"));
            assertTrue(sigDocVal.contains("Computes the area of a rectangle."), sigDocVal);
            assertTrue(sigDocVal.contains("**Returns:** Area in square meters."), sigDocVal);

            List<Map<String, Object>> params = listOfMaps(sig0.get("parameters"));
            assertEquals(2, params.size());
            assertEquals("markdown", mapOf(params.get(0).get("documentation")).get("kind"));
            assertTrue(
                    String.valueOf(mapOf(params.get(0).get("documentation")).get("value"))
                            .contains("Width in meters."));
            assertTrue(
                    String.valueOf(mapOf(params.get(1).get("documentation")).get("value"))
                            .contains("Height in meters."));
        }
    }

    @Test
    void docInheritanceAcrossReExportsOverloadsInterfacesAndInitConstructors() throws Exception {
        String coreSrc =
                """
                # Core shape interface.
                export def Shape = interface (
                    # Scales the shape area.
                    def scaledArea: fn (
                        # Scale multiplier.
                        factor: double
                    ): double # Scaled area result.
                )

                # Canonical reader implementation.
                export def CoreReader = class (
                    # Buffer size in bytes.
                    def cap: int
                ) (
                    # Creates a reader with explicit initial offset.
                    init (
                        # Initial byte offset.
                        offset: int
                    ) -> (
                        this.cap = offset + 16
                    )
                )

                # Computes square root.
                export def sqrt = overload (
                    # Single-precision overload.
                    fn (
                        # Float input.
                        x: float
                    ): float -> (x),
                    # Double-precision overload.
                    fn (
                        # Double input.
                        x: double
                    ): double -> (x)
                )
                """;
        String facadeSrc =
                """
                def core = import("core.ba")

                export def Reader = core.CoreReader
                export def Shape = core.Shape
                export def sqrt = core.sqrt

                export def Box = class (def side: double) implements core.Shape (
                    def scaledArea = fn (factor: double): double -> (this.side * this.side * factor)
                )
                """;
        String mainSrc =
                """
                def f = import("facade.ba")
                def r = f.Reader(64)
                def b = f.Box(2.0)
                def a = b.scaledArea(factor: 3.0)
                def s = f.sqrt(4.0)
                """;
        write("core.ba", coreSrc);
        write("facade.ba", facadeSrc);
        write("main.ba", mainSrc);

        try (BabbleLspHost host = host(false)) {
            open(host, "main.ba", mainSrc);

            // Re-export inherits class doc + param doc
            String hoverReader =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("f.Reader") + 3);
            assertTrue(hoverReader.contains("Canonical reader implementation."), hoverReader);

            // `init` constructor signatureHelp shows init doc & param doc
            Map<String, Object> readerSig =
                    signatureHelpAt(host, "main.ba", mainSrc, mainSrc.indexOf("f.Reader(64)") + 9);
            assertNotNull(readerSig);
            List<Map<String, Object>> rSigs = listOfMaps(readerSig.get("signatures"));
            assertFalse(rSigs.isEmpty());
            assertTrue(
                    String.valueOf(mapOf(rSigs.get(0).get("documentation")).get("value"))
                            .contains("Creates a reader with explicit initial offset."),
                    String.valueOf(rSigs));
            List<Map<String, Object>> rParams = listOfMaps(rSigs.get(0).get("parameters"));
            assertTrue(
                    String.valueOf(mapOf(rParams.get(0).get("documentation")).get("value"))
                            .contains("Initial byte offset."),
                    String.valueOf(rParams));

            // Interface method inheritance: Box.scaledArea has no comment, inherits
            // Shape.scaledArea
            String hoverScaled =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("b.scaledArea") + 3);
            assertTrue(hoverScaled.contains("Scales the shape area."), hoverScaled);
            assertTrue(hoverScaled.contains("`factor`: Scale multiplier."), hoverScaled);
            assertTrue(hoverScaled.contains("**Returns:** Scaled area result."), hoverScaled);

            // Named label on inherited method inherits parameter doc
            String hoverFactorLabel =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("factor: 3.0") + 2);
            assertTrue(hoverFactorLabel.contains("Scale multiplier."), hoverFactorLabel);

            // Re-exported overload shows both arms + per-arm docs in signatureHelp & hover
            String hoverSqrt =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("f.sqrt") + 3);
            assertTrue(hoverSqrt.contains("Computes square root."), hoverSqrt);

            Map<String, Object> sqrtSig =
                    signatureHelpAt(host, "main.ba", mainSrc, mainSrc.indexOf("f.sqrt(4.0)") + 7);
            assertNotNull(sqrtSig);
            List<Map<String, Object>> sSigs = listOfMaps(sqrtSig.get("signatures"));
            assertEquals(2, sSigs.size(), "Expected 2 overload signatures: " + sSigs);
            assertTrue(
                    String.valueOf(mapOf(sSigs.get(0).get("documentation")).get("value"))
                            .contains("Single-precision overload."));
            assertTrue(
                    String.valueOf(mapOf(sSigs.get(1).get("documentation")).get("value"))
                            .contains("Double-precision overload."));
            assertTrue(
                    String.valueOf(
                                    mapOf(
                                                    listOfMaps(sSigs.get(0).get("parameters"))
                                                            .get(0)
                                                            .get("documentation"))
                                            .get("value"))
                            .contains("Float input."));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void deprecatedSemanticsAcrossHoverCompletionSymbolsDiagnosticsAndIncrementalUpdates(
            boolean oracle) throws Exception {
        String libSrc =
                """
                # Old helper.
                # @deprecated Use newFn instead.
                # Continues on next line.
                export def oldFn = fn (x: int): int -> (x + 1)

                # Example showing @deprecated inside code block must NOT deprecate this fn.
                # ```babble
                # # @deprecated Not a real tag
                # ```
                export def newFn = fn (x: int): int -> (x + 2)
                """;
        String mainSrc =
                """
                def lib = import("lib.ba")

                # @deprecated Wrapper also deprecated so internal call is suppressed.
                def legacyWrapper = fn (v: int): int -> (lib.oldFn(v))

                def a = lib.oldFn(10)
                def b = lib.newFn(10)
                def c = lib.ol
                """;
        write("lib.ba", libSrc);
        write("main.ba", mainSrc);

        try (BabbleLspHost host = host(oracle)) {
            open(host, "lib.ba", libSrc);
            open(host, "main.ba", mainSrc);

            // Hover on deprecated call shows Deprecated banner
            String hoverOld =
                    hoverMarkdown(
                            host, "main.ba", mainSrc, mainSrc.indexOf("def a = lib.oldFn") + 13);
            assertTrue(
                    hoverOld.contains(
                            "> **Deprecated:** Use newFn instead. Continues on next line."),
                    hoverOld);
            assertTrue(hoverOld.contains("Old helper."), hoverOld);

            // Hover on `newFn` is NOT deprecated
            String hoverNew =
                    hoverMarkdown(
                            host, "main.ba", mainSrc, mainSrc.indexOf("def b = lib.newFn") + 13);
            assertFalse(hoverNew.contains("> **Deprecated"), hoverNew);

            // Completion item carries CompletionItemTag.Deprecated ([1])
            List<Map<String, Object>> compItems =
                    completionsAt(host, "main.ba", mainSrc, mainSrc.indexOf("lib.ol") + 6);
            Map<String, Object> oldItem = findItem(compItems, "oldFn");
            assertNotNull(oldItem, "Expected oldFn in completions: " + compItems);
            assertEquals(List.of(1), oldItem.get("tags"), "Expected Deprecated tag on completion");

            // documentSymbol carries SymbolTag.Deprecated ([1]) for oldFn but NOT newFn
            List<Map<String, Object>> docSyms =
                    listOfMaps(
                            ask(
                                    host,
                                    "textDocument/documentSymbol",
                                    Map.of("textDocument", Map.of("uri", uri("lib.ba")))));
            Map<String, Object> oldSym = findByName(docSyms, "oldFn");
            Map<String, Object> newSym = findByName(docSyms, "newFn");
            assertNotNull(oldSym);
            assertNotNull(newSym);
            assertEquals(List.of(1), oldSym.get("tags"));
            assertNull(newSym.get("tags"));

            // workspace/symbol carries SymbolTag.Deprecated ([1])
            List<Map<String, Object>> wsSyms =
                    listOfMaps(ask(host, "workspace/symbol", Map.of("query", "oldFn")));
            Map<String, Object> wsOld = findByName(wsSyms, "oldFn");
            assertNotNull(wsOld);
            assertEquals(List.of(1), wsOld.get("tags"));

            // Usage-site diagnostic: Hint (4) + DiagnosticTag.Deprecated ([2]) on `def a =
            // lib.oldFn(10)`,
            // suppressed inside `legacyWrapper`!
            List<Map<String, Object>> diags = pullDiagnostics(host, "main.ba");
            List<Map<String, Object>> depDiags =
                    diags.stream().filter(d -> "deprecated".equals(d.get("code"))).toList();
            assertEquals(
                    1,
                    depDiags.size(),
                    "Expected exactly 1 non-suppressed deprecated hint (outside legacyWrapper), got: "
                            + depDiags);
            Map<String, Object> dd = depDiags.get(0);
            assertEquals(4, dd.get("severity"));
            assertEquals(List.of(2), dd.get("tags"));
            assertTrue(
                    String.valueOf(dd.get("message")).contains("Use newFn instead."),
                    String.valueOf(dd));
            // Verify it's on the `def a = lib.oldFn(10)` line (0-based line 5), NOT inside
            // legacyWrapper (line 3)
            int diagLine =
                    ((Number) mapOf(mapOf(dd.get("range")).get("start")).get("line")).intValue();
            assertEquals(5, diagLine, "Expected hint on line 5, got: " + dd);

            // Incremental invalidation: removing @deprecated from lib.ba clears hint in open
            // main.ba
            String updatedLib =
                    """
                    # Restored helper.
                    export def oldFn = fn (x: int): int -> (x + 1)

                    export def newFn = fn (x: int): int -> (x + 2)
                    """;
            change(host, "lib.ba", 2, updatedLib);
            List<Map<String, Object>> diagsAfter = pullDiagnostics(host, "main.ba");
            long depCountAfter =
                    diagsAfter.stream().filter(d -> "deprecated".equals(d.get("code"))).count();
            assertEquals(
                    0, depCountAfter, "Expected deprecated hint cleared after edit: " + diagsAfter);
        }
    }

    @Test
    void hoverLayoutPlacesOracleMetadataAboveRuleAndDocAndSupportsBareBuiltins() throws Exception {
        String text =
                """
                # Multi-line doc comment
                # explaining the function.
                export def greet = fn io (name: string): void -> (
                    println("hi ", name)
                )
                def _ = greet("world")
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(true)) {
            open(host, "main.ba", text);

            String hoverGreet =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("greet(\"world\")") + 1);
            int ruleIdx = hoverGreet.indexOf("\n---\n");
            int docIdx = hoverGreet.indexOf("Multi-line doc comment");
            assertTrue(
                    ruleIdx > 0 && docIdx > ruleIdx, "Expected --- before doc body: " + hoverGreet);
            int effectsIdx = hoverGreet.indexOf("**Effects:**");
            if (effectsIdx >= 0) {
                assertTrue(
                        effectsIdx < ruleIdx,
                        "Expected metadata above --- separator: " + hoverGreet);
            }

            // Bare built-in hover (`println`)
            String hoverPrintln =
                    hoverMarkdown(host, "main.ba", text, text.indexOf("println(") + 2);
            assertTrue(hoverPrintln.contains("println"), hoverPrintln);
            assertTrue(hoverPrintln.contains("newline"), hoverPrintln);

            // Bare built-in completion (`print` / `println` carry docs)
            String compSrc = "def f = fn io (): void -> (\n    pri\n)\n";
            write("comp.ba", compSrc);
            open(host, "comp.ba", compSrc);
            List<Map<String, Object>> items =
                    completionsAt(host, "comp.ba", compSrc, compSrc.indexOf("pri") + 3);
            Map<String, Object> printlnItem = findItem(items, "println");
            assertNotNull(printlnItem);
            assertTrue(docValueOf(printlnItem).contains("newline"), String.valueOf(printlnItem));
        }
    }

    @Test
    void mcpSymbolsIncludeDocSummaryAndDeprecatedFlag() throws Exception {
        String text =
                """
                # First paragraph summary.
                # Still first paragraph.
                #
                # Second paragraph details omitted from summary.
                export def compute = fn (x: int): int -> (x + 1)

                # Legacy compute function.
                # @deprecated Use compute.
                export def oldCompute = fn (x: int): int -> (x + 1)
                """;
        write("main.ba", text);
        try (BabbleLspHost host = host(false)) {
            String respJson =
                    host.handleMcpMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            1,
                                            "method",
                                            "tools/call",
                                            "params",
                                            Map.of(
                                                    "name",
                                                    "babble_symbols",
                                                    "arguments",
                                                    Map.of("uri", uri("main.ba"))))));
            List<Map<String, Object>> syms = parseMcpToolJsonList(respJson);
            Map<String, Object> compSym = findByName(syms, "compute");
            Map<String, Object> oldSym = findByName(syms, "oldCompute");
            assertNotNull(compSym);
            assertNotNull(oldSym);
            assertEquals("First paragraph summary. Still first paragraph.", compSym.get("doc"));
            assertNull(compSym.get("deprecated"));
            assertEquals("Legacy compute function.", oldSym.get("doc"));
            assertEquals(Boolean.TRUE, oldSym.get("deprecated"));

            // Filtered MCP query also includes doc & deprecated
            String filteredJson =
                    host.handleMcpMessage(
                            JSON.std.asString(
                                    Map.of(
                                            "jsonrpc",
                                            "2.0",
                                            "id",
                                            2,
                                            "method",
                                            "tools/call",
                                            "params",
                                            Map.of(
                                                    "name",
                                                    "babble_symbols",
                                                    "arguments",
                                                    Map.of(
                                                            "uri",
                                                            uri("main.ba"),
                                                            "exportedOnly",
                                                            true)))));
            List<Map<String, Object>> filtered = parseMcpToolJsonList(filteredJson);
            Map<String, Object> oldFiltered = findByName(filtered, "oldCompute");
            assertNotNull(oldFiltered);
            assertEquals("Legacy compute function.", oldFiltered.get("doc"));
            assertEquals(Boolean.TRUE, oldFiltered.get("deprecated"));
        }
    }

    @Test
    void edgeCasesNonDuplicatedInterfaceTrailingReExportOverrideCycleAndDeprecatedEnum()
            throws Exception {
        String coreSrc =
                """
                export def Iface = interface (
                    def singleLine: fn (): double # Only trailing comment here.
                )

                # Core function doc.
                # @deprecated Use v2 instead.
                export def legacy = fn (
                    # Input count.
                    n: int
                ): int -> (n)

                export def Status = enum (
                    # @deprecated Use ACTIVE.
                    def LEGACY
                    def ACTIVE
                )
                """;
        String facadeSrc =
                """
                def core = import("core.ba")

                # Facade-specific overview.
                export def legacy = core.legacy

                export def cycA = cycB
                export def cycB = cycA
                """;
        String mainSrc =
                """
                def core = import("core.ba")
                def fac = import("facade.ba")

                def useIface = fn (i: core.Iface): double -> (i.singleLine())
                def r = fac.legacy(3)
                def st = core.Status.LEGACY
                def cy = fac.cycA
                """;
        write("core.ba", coreSrc);
        write("facade.ba", facadeSrc);
        write("main.ba", mainSrc);

        try (BabbleLspHost host = host(false)) {
            open(host, "main.ba", mainSrc);

            // Single-line interface method with ONLY trailing comment must NOT duplicate it in
            // **Returns:**
            String hoverSingle =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("singleLine()") + 2);
            assertTrue(hoverSingle.contains("Only trailing comment here."), hoverSingle);
            assertFalse(
                    hoverSingle.contains("**Returns:**"),
                    "Should not duplicate single-line trailing comment as Returns: " + hoverSingle);

            // Re-export with explicit doc overrides body while inheriting @deprecated & param doc
            String hoverLegacy =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("fac.legacy") + 5);
            assertTrue(hoverLegacy.contains("Facade-specific overview."), hoverLegacy);
            assertFalse(hoverLegacy.contains("Core function doc."), hoverLegacy);
            assertTrue(hoverLegacy.contains("> **Deprecated:** Use v2 instead."), hoverLegacy);
            assertTrue(hoverLegacy.contains("`n`: Input count."), hoverLegacy);

            // Mutual alias cycle must not stack-overflow
            String hoverCyc =
                    hoverMarkdown(host, "main.ba", mainSrc, mainSrc.indexOf("fac.cycA") + 5);
            assertNotNull(hoverCyc);

            // Usage-site diagnostics include both re-exported deprecated fn AND deprecated enum
            // member
            List<Map<String, Object>> diags = pullDiagnostics(host, "main.ba");
            List<Map<String, Object>> depDiags =
                    diags.stream().filter(d -> "deprecated".equals(d.get("code"))).toList();
            assertEquals(2, depDiags.size(), "Expected 2 deprecated hints: " + depDiags);
            String allMsgs = depDiags.toString();
            assertTrue(allMsgs.contains("Use v2 instead."), allMsgs);
            assertTrue(allMsgs.contains("Use ACTIVE."), allMsgs);
        }
    }

    @Test
    void formatterPreservesMultilineFnReturnTypeCommentsIdempotently() throws Exception {
        String src =
                """
                # Computes area.
                export def area = fn (
                    # Width in meters.
                    width: double,
                    height: double # Height in meters.
                ):
                    # Area in square meters.
                    double -> (
                    width * height
                )

                export def perimeter = fn (
                    width: double, # Width.
                    height: double # Height.
                ): double # Perimeter.
                -> (
                    2.0 * (width + height)
                )
                """;
        String first = Formatter.format(src, "test.ba");
        assertNotNull(first, "Formatter should accept relaxed fn-header newlines");
        String second = Formatter.format(first, "test.ba");
        assertEquals(first, second, "Formatting multiline fn return comments must be idempotent");
        assertTrue(first.contains("# Area in square meters."), first);
        assertTrue(first.contains("# Perimeter."), first);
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
        return h;
    }

    private void open(BabbleLspHost host, String rel, String text) throws IOException {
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
                                                text)))));
        host.drainNotifications();
    }

    private void change(BabbleLspHost host, String rel, int version, String newText)
            throws IOException {
        host.handleLspMessage(
                toJson(
                        Map.of(
                                "jsonrpc",
                                "2.0",
                                "method",
                                "textDocument/didChange",
                                "params",
                                Map.of(
                                        "textDocument",
                                        Map.of("uri", uri(rel), "version", version),
                                        "contentChanges",
                                        List.of(Map.of("text", newText))))));
        host.drainNotifications();
    }

    private Object ask(BabbleLspHost host, String method, Map<String, Object> params)
            throws IOException {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("jsonrpc", "2.0");
        req.put("id", 42);
        req.put("method", method);
        req.put("params", params);
        String raw = host.handleLspMessage(toJson(req));
        assertNotNull(raw, "Expected response for " + method);
        Map<String, Object> resp = JSON.std.mapFrom(raw);
        assertNull(resp.get("error"), "Unexpected JSON-RPC error: " + resp);
        return resp.get("result");
    }

    private String hoverMarkdown(BabbleLspHost host, String rel, String text, int offset)
            throws IOException {
        Object res =
                ask(
                        host,
                        "textDocument/hover",
                        Map.of(
                                "textDocument",
                                Map.of("uri", uri(rel)),
                                "position",
                                posOf(text, offset)));
        assertNotNull(res, "Expected non-null hover at offset " + offset);
        Map<String, Object> contents = mapOf(mapOf(res).get("contents"));
        assertEquals("markdown", contents.get("kind"));
        return String.valueOf(contents.get("value"));
    }

    private List<Map<String, Object>> completionsAt(
            BabbleLspHost host, String rel, String text, int offset) throws IOException {
        Object res =
                ask(
                        host,
                        "textDocument/completion",
                        Map.of(
                                "textDocument",
                                Map.of("uri", uri(rel)),
                                "position",
                                posOf(text, offset)));
        assertNotNull(res);
        if (res instanceof Map<?, ?> m) {
            return listOfMaps(m.get("items"));
        }
        return listOfMaps(res);
    }

    private Map<String, Object> signatureHelpAt(
            BabbleLspHost host, String rel, String text, int offset) throws IOException {
        Object res =
                ask(
                        host,
                        "textDocument/signatureHelp",
                        Map.of(
                                "textDocument",
                                Map.of("uri", uri(rel)),
                                "position",
                                posOf(text, offset)));
        return res == null ? null : mapOf(res);
    }

    private List<Map<String, Object>> pullDiagnostics(BabbleLspHost host, String rel)
            throws IOException {
        Object res =
                ask(
                        host,
                        "textDocument/diagnostic",
                        Map.of("textDocument", Map.of("uri", uri(rel))));
        return listOfMaps(mapOf(res).get("items"));
    }

    private static Map<String, Object> posOf(String text, int offset) {
        int line = 0;
        int col = 0;
        for (int i = 0; i < offset; i++) {
            if (text.charAt(i) == '\n') {
                line++;
                col = 0;
            } else {
                col++;
            }
        }
        return Map.of("line", line, "character", col);
    }

    private static String toJson(Object obj) throws IOException {
        return JSON.std.asString(obj);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> mapOf(Object o) {
        return (Map<String, Object>) o;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> listOfMaps(Object o) {
        if (o == null) {
            return List.of();
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (Object item : (List<Object>) o) {
            out.add((Map<String, Object>) item);
        }
        return out;
    }

    private static Map<String, Object> findItem(List<Map<String, Object>> items, String label) {
        for (Map<String, Object> it : items) {
            if (label.equals(it.get("label"))) {
                return it;
            }
        }
        return null;
    }

    private static Map<String, Object> findByName(List<Map<String, Object>> items, String name) {
        for (Map<String, Object> it : items) {
            if (name.equals(it.get("name"))) {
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
        return String.valueOf(doc);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> parseMcpToolJsonList(String respJson)
            throws IOException {
        Map<String, Object> resp = JSON.std.mapFrom(respJson);
        Map<String, Object> result = mapOf(resp.get("result"));
        List<Object> content = (List<Object>) result.get("content");
        String text = String.valueOf(mapOf(content.get(0)).get("text"));
        return listOfMaps(JSON.std.listFrom(text));
    }
}
