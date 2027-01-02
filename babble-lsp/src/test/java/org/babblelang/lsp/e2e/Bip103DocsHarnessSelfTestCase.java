package org.babblelang.lsp.e2e;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

/**
 * Self-test for {@link Bip103DocsE2EHarness} and {@link Bip103DocsAssertions} verifying both
 * pass-on-valid and fail-on-invalid semantics over live {@code std/gpu} and isolated
 * {@code @TempDir} synthetic workspaces.
 */
@Execution(ExecutionMode.SAME_THREAD)
class Bip103DocsHarnessSelfTestCase {

    private static final String VALID_CORE_BA =
            """
            # Core 2D measurement primitives and stateful counters.
            #
            # All linear dimensions use meters unless noted otherwise.

            # Measurable geometric figure.
            export def Measurable = interface (
                # Computes scaled linear perimeter measure.
                def measure: fn (
                    # Multiplicative scale factor.
                    scale: double,
                ):
                    # Scaled linear measure in meters.
                    double
            )

            # Axis-aligned rectangle dimensions.
            export def Rect = record (
                width: double,   # Horizontal extent in meters.
                height: double,  # Vertical extent in meters.
            ) implements Measurable (
                def measure = fn (scale: double): double -> ((this.width + this.height) * scale)
            )

            # Monotonic step counter.
            export def Counter = class (
                # Increment added on each step.
                def step: int,
            ) (
                private var current: int = 0

                # Advances the counter by `step` and returns the updated value.
                def next = fn mut (): int -> (
                    this.current += this.step
                    this.current
                )
            )

            # Computes the surface area of a rectangle.
            #
            # ```babble
            # def a = computeArea(Rect(2.0, 3.0))
            # ```
            export def computeArea = fn (
                # Rectangle to measure.
                r: Rect,
            ):
                # Area in square meters.
                double -> (r.width * r.height)

            # Scales an integer or floating-point measurement.
            export def scaleValue = overload (
                # Scales a discrete integer count.
                fn (
                    # Base integer count.
                    v: int,
                    # Integer multiplier.
                    factor: int,
                ): int -> (v * factor),
                # Scales a continuous floating-point value.
                fn (
                    # Base floating-point measurement.
                    v: double,
                    # Continuous scale multiplier.
                    factor: double,
                ): double -> (v * factor),
            )

            # Computes rectangle area for v1 callers.
            # @deprecated Use `computeArea(r)` instead.
            export def legacyArea = fn (
                # Input rectangle.
                r: Rect,
            ): double -> (computeArea(r))
            """;

    private static final String VALID_FACADE_BA =
            """
            # Public measurement facade re-exporting core primitives.
            #
            # Preserves automatic `BIP103-D5` alias documentation inheritance.

            def core = import("./core.ba")

            # Human-readable unit label for surface areas.
            export def AreaUnit = type string

            # --- Public Re-exports ---

            #@ keep-sorted:on
            export def Counter = core.Counter
            export def Measurable = core.Measurable
            export def Rect = core.Rect
            export def computeArea = core.computeArea
            export def legacyArea = core.legacyArea
            export def scaleValue = core.scaleValue
            #@ keep-sorted:off
            """;

    @Test
    void repoRootResolvesAndSharedHarnessVerifiesLiveStdGpu() {
        Path root = Bip103DocsE2EHarness.resolveRepoRoot();
        assertTrue(Files.isDirectory(root.resolve("babble-lsp")));
        Bip103DocsE2EHarness h = Bip103DocsE2EHarness.repoInstance();
        assertEquals(root, h.workspaceRoot());
        assertEquals(9, h.mcpToolsList().size());

        String headerDoc = h.assertModuleHeaderViaLsp("std/gpu");
        assertFalse(headerDoc.isBlank());
        Map<String, Map<String, Object>> exports =
                h.assertExportsDocumented(
                        "babble-std://std/gpu.ba",
                        "isAvailable",
                        "deviceName",
                        "maxBufferSize",
                        "vramUsedBytes",
                        "sync",
                        "setVramBudgetBytes");
        assertEquals(6, exports.size());
        h.assertFormattedClean("babble-core/src/main/resources/org/babblelang/std/gpu.ba");
        long loc =
                h.assertPhysicalLocAtMost(
                        "babble-core/src/main/resources/org/babblelang/std/gpu.ba",
                        Bip103DocsE2EHarness.HARD_MAX_LOC);
        assertTrue(loc > 0);

        // close() on repoInstance() must be a safe no-op so shared suites stay alive.
        h.close();
        assertEquals(9, h.mcpToolsList().size());
    }

    @Test
    void validSyntheticWorkspacePassesMcpOutlineFilteredExportsAndMembers(@TempDir Path tmp)
            throws IOException {
        writeValidWorkspace(tmp);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            h.assertFormattedClean(tmp.resolve("valid"));
            h.assertModuleHeaderOnDisk("valid/core.ba");
            h.assertModuleHeaderOnDisk("valid/facade.ba");

            Map<String, Map<String, Object>> coreExports =
                    h.assertExportsDocumented(
                            "valid/core.ba",
                            "Measurable",
                            "Rect",
                            "Counter",
                            "computeArea",
                            "scaleValue",
                            "legacyArea");
            assertEquals(Boolean.TRUE, coreExports.get("legacyArea").get("deprecated"));
            String areaSummary = String.valueOf(coreExports.get("computeArea").get("doc"));
            assertFalse(areaSummary.contains("```"));

            Map<String, Map<String, Object>> facadeExports =
                    h.assertExportsDocumented(
                            "valid/facade.ba",
                            "AreaUnit",
                            "Counter",
                            "Measurable",
                            "Rect",
                            "computeArea",
                            "legacyArea",
                            "scaleValue");
            assertEquals(areaSummary, facadeExports.get("computeArea").get("doc"));
            assertEquals(Boolean.TRUE, facadeExports.get("legacyArea").get("deprecated"));

            h.assertChildrenDocumented("valid/core.ba", "Rect", "width", "height", "measure");
            h.assertChildrenDocumented("valid/core.ba", "Counter", "step", "next");

            URI coreUri = h.fileUri("valid/core.ba");
            assertFalse(h.mcpSymbols(coreUri, true).isEmpty());
            assertFalse(h.mcpSymbolsFiltered(coreUri, "Rect", "record", true).isEmpty());
            assertFalse(h.mcpWorkspaceSymbols("computeArea").isEmpty());
            Bip103DocsE2EHarness.LspPos rectPos =
                    Bip103DocsE2EHarness.offsetToPos(
                            VALID_CORE_BA, VALID_CORE_BA.indexOf("export def Rect") + 12);
            String mcpHov = h.mcpHover(coreUri, rectPos.line(), rectPos.character());
            assertTrue(mcpHov.contains("Axis-aligned rectangle"));
            String ephHov =
                    h.mcpHoverEphemeral(
                            h.fileUri("valid/ephemeral.ba"),
                            "# Ephemeral value.\nexport def val: int = 7\n",
                            1,
                            12);
            assertTrue(ephHov.contains("Ephemeral value."));
            Bip103DocsE2EHarness.LspPos dotWidthPos =
                    Bip103DocsE2EHarness.offsetToPos(
                            VALID_CORE_BA, VALID_CORE_BA.indexOf("this.width") + 5);
            assertFalse(
                    h.mcpCompletions(coreUri, dotWidthPos.line(), dotWidthPos.character())
                            .isEmpty());
            assertTrue(h.mcpDiagnostics(coreUri).isEmpty());
            assertEquals("def x = 1 + 2\n", h.mcpFormat("def   x=1+2\n"));
            assertTrue(h.mcpExplain("E0201").contains("E0201"));
        }
    }

    @Test
    void validSyntheticWorkspacePassesLspVirtualDocFiveSurfacesOverloadAndDeprecatedHint(
            @TempDir Path tmp) throws IOException {
        writeValidWorkspace(tmp);
        String callerCode =
                """
                def fac = import("./facade.ba")
                export def probe = fn (): double -> (
                    def r = fac.Rect(width: 3.0, height: 4.0)
                    def w = r.width
                    def m = r.measure(2.0)
                    def a = fac.computeArea(r)
                    def s = fac.scaleValue(a, 1.5)
                    def old = fac.legacyArea(r)
                    w + m + s + old
                )
                """;
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            assertFalse(h.assertModuleHeaderViaLsp("valid", "./core.ba").isBlank());
            assertFalse(h.assertModuleHeaderViaLsp("valid", "./facade.ba").isBlank());

            h.withVirtualDocVoid(
                    "valid",
                    callerCode,
                    vdoc -> {
                        List<Map<String, Object>> diags = vdoc.assertNoErrorDiagnostics();
                        boolean sawDeprecatedHint =
                                diags.stream()
                                        .anyMatch(d ->
                                                d.get("severity") instanceof Number n
                                                        && n.intValue() == 4
                                                        && "deprecated".equals(d.get("code")));
                        assertTrue(
                                sawDeprecatedHint,
                                "Expected deprecated Hint diagnostic, got: " + diags);

                        String rectHover = vdoc.hoverAt("Rect(", 2);
                        Bip103DocsE2EHarness.assertHoverHasParameters(
                                "Rect ctor", rectHover, List.of("width", "height"));

                        String labelHover = vdoc.hoverAt("width:", 2);
                        assertTrue(labelHover.contains("Horizontal extent in meters."), labelHover);

                        String fieldHover = vdoc.hoverAt("r.width", 4);
                        assertTrue(fieldHover.contains("Horizontal extent in meters."), fieldHover);

                        List<Map<String, Object>> dotItems = vdoc.completionsAt("r.width", 2);
                        Map<String, Object> widthItem =
                                dotItems.stream()
                                        .filter(it -> "width".equals(it.get("label")))
                                        .findFirst()
                                        .orElse(null);
                        assertNotNull(widthItem);
                        assertTrue(
                                Bip103DocsAssertions.extractMarkdownValue(
                                                widthItem.get("documentation"))
                                        .contains("Horizontal extent in meters."));

                        String measureHover = vdoc.hoverAt("measure(", 3);
                        Bip103DocsE2EHarness.assertHoverHasParameters(measureHover, "scale");
                        Bip103DocsE2EHarness.assertHoverHasReturns("Rect.measure", measureHover);
                        Bip103DocsE2EHarness.assertSignatureHelpHasParameters(
                                "Rect.measure sigHelp",
                                vdoc.signatureHelpAt("measure(", 8),
                                0,
                                true);

                        String areaHover = vdoc.hoverAt("computeArea(", 4);
                        Bip103DocsE2EHarness.assertHoverHasParameters(areaHover, "r");
                        Bip103DocsE2EHarness.assertHoverHasReturns("computeArea", areaHover);
                        assertTrue(areaHover.contains("```babble"));

                        Map<String, Object> scaleSig = vdoc.signatureHelpAt("scaleValue(a, ", 14);
                        Bip103DocsE2EHarness.assertSignatureHelpHasParameters(
                                "scaleValue sigHelp", scaleSig, 1, true);
                        assertEquals(
                                2,
                                Bip103DocsAssertions.extractMapList(scaleSig.get("signatures"))
                                        .size());

                        String depHover = vdoc.hoverAt("legacyArea(", 4);
                        assertTrue(depHover.contains("> **Deprecated:**"), depHover);

                        assertFalse(vdoc.documentSymbols().isEmpty());
                        assertFalse(h.lspWorkspaceSymbols("Rect").isEmpty());
                        assertNotNull(vdoc.publishedDiagnostics());
                    });

            try (Stream<Path> files = Files.list(tmp.resolve("valid"))) {
                Set<String> names =
                        files.map(p -> p.getFileName().toString())
                                .collect(java.util.stream.Collectors.toSet());
                assertEquals(Set.of("core.ba", "facade.ba"), names);
            }
        }
    }

    @Test
    void invalidMissingBlankLineAfterModuleHeaderFailsAssertion(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("no_header_gap.ba"),
                "# Top comment touching code.\nexport def x: int = 1\n",
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError e1 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertModuleHeaderViaLsp("invalid", "./no_header_gap.ba"));
            assertFalse(e1.getMessage().isBlank());
            AssertionError e2 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertModuleHeaderOnDisk("invalid/no_header_gap.ba"));
            assertFalse(e2.getMessage().isBlank());
        }
    }

    @Test
    void invalidLeakedBannerAboveKeepSortedAndBareGroupHeadingFailAssertion(@TempDir Path tmp)
            throws IOException {
        writeValidWorkspace(tmp);
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("banner_leak.ba"),
                """
                # Module header with gap.

                def core = import("../valid/core.ba")

                # --- Leaked Re-export Section ---
                #@ keep-sorted:on
                export def Rect = core.Rect
                #@ keep-sorted:off
                """,
                StandardCharsets.UTF_8);
        Files.writeString(
                inv.resolve("group_leak.ba"),
                """
                # Module header with gap.

                # Public constants
                export def K: int = 1
                """,
                StandardCharsets.UTF_8);
        Files.writeString(
                inv.resolve("fdlibm_tag.ba"),
                """
                # Module header with gap.

                # fdlibm s_expm1.c
                export def expm1 = fn (x: double): double -> (x)
                """,
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError b1 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/banner_leak.ba", "Rect"));
            assertFalse(b1.getMessage().isBlank());
            AssertionError b2 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/group_leak.ba", "K"));
            assertFalse(b2.getMessage().isBlank());
            AssertionError b3 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/fdlibm_tag.ba", "expm1"));
            assertFalse(b3.getMessage().isBlank());
        }
    }

    @Test
    void invalidForbiddenJavadocTagsAndHeadingDelimitersFailAssertion(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("raw_tags.ba"),
                """
                # Module header.

                # Doubles an integer.
                # @param a Input integer.
                export def dbl = fn (a: int): int -> (a * 2)
                """,
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError e1 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/raw_tags.ba", "dbl"));
            assertFalse(e1.getMessage().isBlank());
        }
        for (String bad :
                List.of(
                        "Returns count. @return total items.",
                        "Returns count. @returns total items.",
                        "Throws on IO. @throws IoError when closed.",
                        "/** Legacy Javadoc block */",
                        "## Raw Markdown Heading")) {
            AssertionError err =
                    assertThrows(
                            AssertionError.class,
                            () -> Bip103DocsE2EHarness.assertCleanBip103Doc("bad-tag", bad));
            assertFalse(err.getMessage().isBlank());
        }
    }

    @Test
    void invalidSpaceBeforeColonOrSemicolonFailsAssertionWhileCodeSpansPass(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("bad_punct.ba"),
                "# Module header.\n\n# Bad colon" + " : value.\nexport def x: int = 1\n",
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError e1 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/bad_punct.ba", "x"));
            assertFalse(e1.getMessage().isBlank());
        }
        AssertionError semiErr =
                assertThrows(
                        AssertionError.class,
                        () ->
                                Bip103DocsE2EHarness.assertCleanBip103Summary(
                                        "semi", "First clause" + " ; second clause."));
        assertFalse(semiErr.getMessage().isBlank());

        // Spaces around colons/semicolons inside inline backticks, code fences, or URLs must pass.
        String validWithCode =
                "Evaluates `a"
                        + " : int"
                        + " ; b` against https://example.com:8443/v1 cleanly.\n\n```babble\ndef x"
                        + " : int = 1"
                        + " ; x\n```";
        assertEquals(
                validWithCode, Bip103DocsE2EHarness.assertCleanBip103Doc("code-ok", validWithCode));
    }

    @Test
    void invalidBleedingBulletsIntoFirstParagraphSummaryFailsAssertion(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("bleeding_bullets.ba"),
                """
                # Module header.

                # Computes area of a shape.
                # - width must be positive
                # - height must be positive
                export def h = fn (): int -> (2)
                """,
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError err =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/bleeding_bullets.ba", "h"));
            assertFalse(err.getMessage().isBlank());
        }
    }

    @Test
    void invalidUndocumentedExportAndUndocumentedChildMemberFailAssertion(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("undocumented.ba"),
                """
                # Module header.

                export def mystery = fn (x: int): int -> (x)

                # Documented pair with undocumented fields.
                export def Pair = record (a: int, b: int)
                """,
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError e1 =
                    assertThrows(
                            AssertionError.class,
                            () -> h.assertExportsDocumented("invalid/undocumented.ba"));
            assertFalse(e1.getMessage().isBlank());
            AssertionError e2 =
                    assertThrows(
                            AssertionError.class,
                            () ->
                                    h.assertChildrenDocumented(
                                            "invalid/undocumented.ba", "Pair", "a", "b"));
            assertFalse(e2.getMessage().isBlank());
        }
    }

    @Test
    void invalidMissingHoverParamsOrReturnsAndSignatureHelpMismatchFailAssertion(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Files.writeString(
                inv.resolve("no_param_docs.ba"),
                """
                # Module header.

                # Doubles x without parameter or return comments.
                export def dbl = fn (x: int): int -> (x * 2)
                """,
                StandardCharsets.UTF_8);
        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            h.withVirtualDocVoid(
                    "invalid",
                    "def m = import(\"./no_param_docs.ba\")\n"
                            + "export def p = fn (): int -> (m.dbl(4))\n",
                    vdoc -> {
                        String hover = vdoc.hoverAt("dbl(", 2);
                        AssertionError pErr =
                                assertThrows(
                                        AssertionError.class,
                                        () ->
                                                Bip103DocsE2EHarness.assertHoverHasParameters(
                                                        hover, "x"));
                        assertFalse(pErr.getMessage().isBlank());

                        AssertionError rErr =
                                assertThrows(
                                        AssertionError.class,
                                        () ->
                                                Bip103DocsE2EHarness.assertHoverHasReturns(
                                                        "dbl", hover));
                        assertFalse(rErr.getMessage().isBlank());

                        Map<String, Object> sig = vdoc.signatureHelpAt("dbl(", 4);
                        AssertionError sErr =
                                assertThrows(
                                        AssertionError.class,
                                        () ->
                                                Bip103DocsE2EHarness
                                                        .assertSignatureHelpHasParameters(
                                                                "dbl sig", sig, 0, true));
                        assertFalse(sErr.getMessage().isBlank());
                    });
        }
    }

    @Test
    void invalidUnformattedSourceSyntaxErrorAndOver2000LocCeilingFailAssertions(@TempDir Path tmp)
            throws IOException {
        Path inv = tmp.resolve("invalid");
        Files.createDirectories(inv);
        Path unformatted = inv.resolve("unformatted.ba");
        Files.writeString(
                unformatted, "export def   ugly=fn(x:int):int->(x+1)\n", StandardCharsets.UTF_8);

        Path broken = inv.resolve("broken.ba");
        Files.writeString(broken, "export def broken = (\n", StandardCharsets.UTF_8);

        Path hugeDir = tmp.resolve("babble-synth/src/main/babble");
        Files.createDirectories(hugeDir);
        StringBuilder huge = new StringBuilder("# Synthetic huge module.\n\n");
        for (int i = 0; i < 2_004; i++) {
            huge.append("def v").append(i).append(": int = ").append(i).append('\n');
        }
        Path hugeFile = hugeDir.resolve("huge.ba");
        Files.writeString(hugeFile, huge.toString(), StandardCharsets.UTF_8);

        try (Bip103DocsE2EHarness h = Bip103DocsE2EHarness.forWorkspace(tmp)) {
            AssertionError f1 =
                    assertThrows(AssertionError.class, () -> h.assertFormattedClean(unformatted));
            assertFalse(f1.getMessage().isBlank());

            AssertionError f2 =
                    assertThrows(AssertionError.class, () -> h.assertFormattedClean(broken));
            assertFalse(f2.getMessage().isBlank());

            AssertionError l1 =
                    assertThrows(
                            AssertionError.class,
                            () ->
                                    h.assertPhysicalLocAtMost(
                                            "babble-synth/src/main/babble/huge.ba",
                                            Bip103DocsE2EHarness.HARD_MAX_LOC));
            assertFalse(l1.getMessage().isBlank());

            AssertionError l2 =
                    assertThrows(
                            AssertionError.class, h::assertAllProductionBaFilesUnderHardCeiling);
            assertFalse(l2.getMessage().isBlank());
        }
    }

    private static void writeValidWorkspace(Path tmp) throws IOException {
        Path validDir = tmp.resolve("valid");
        Files.createDirectories(validDir);
        Files.writeString(validDir.resolve("core.ba"), VALID_CORE_BA, StandardCharsets.UTF_8);
        Files.writeString(validDir.resolve("facade.ba"), VALID_FACADE_BA, StandardCharsets.UTF_8);
    }
}
