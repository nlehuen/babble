package org.babblelang.tests;

import java.io.ByteArrayInputStream;
import java.util.List;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.DebugIndex;
import org.babblelang.common.SourceSpan;
import org.babblelang.runtime.jvm.BabbleException;
import org.babblelang.runtime.jvm.BabbleStackTrace;
import org.babblelang.runtime.jvm.RuntimeDiagnosticFormat;
import org.babblelang.runtime.jvm.ThrownException;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

/** Unit tests for {@code java.base}-only {@code BIP062} runtime metadata and stack demangling. */
public class DebugMetadataCoreTestCase {

    @Test
    public void sourceSpanMergeAndContains() {
        SourceSpan a = new SourceSpan("core/math.ba", 2, 5, 2, 10, 20, 25);
        SourceSpan b = new SourceSpan("core/math.ba", 2, 12, 3, 4, 27, 40);
        SourceSpan merged = a.merge(b);
        Assertions.assertEquals("core/math.ba", merged.sourceName());
        Assertions.assertEquals(2, merged.line());
        Assertions.assertEquals(5, merged.column());
        Assertions.assertEquals(3, merged.endLine());
        Assertions.assertEquals(4, merged.endColumn());
        Assertions.assertEquals(20, merged.startIndex());
        Assertions.assertEquals(40, merged.stopIndex());
        Assertions.assertTrue(merged.contains(a));
        Assertions.assertTrue(merged.contains(b));
        Assertions.assertFalse(a.contains(b));

        // Cross-file merge preserves receiver.
        SourceSpan otherFile = new SourceSpan("other.ba", 1, 1, 1, 5, 0, 4);
        Assertions.assertEquals(a, a.merge(otherFile));
        Assertions.assertFalse(a.contains(otherFile));
        Assertions.assertEquals(a, SourceSpan.UNKNOWN.merge(a));
        Assertions.assertEquals(a, a.merge(SourceSpan.UNKNOWN));
        Assertions.assertEquals("renamed.ba", a.withSourceName("renamed.ba").sourceName());
    }

    @Test
    public void debugIndexRoundTripAndCoarseMerge() throws Exception {
        SourceSpan s1 = new SourceSpan("core/math.ba", 14, 12, 14, 16);
        SourceSpan s2 = new SourceSpan("core/math.ba", 14, 20, 14, 24);
        List<BabbleFrame> chain =
                List.of(
                        new BabbleFrame("core/math.ba", "clamp", 14, true),
                        new BabbleFrame("core/camera.ba", "Camera.renderPixel", 87, false));
        DebugIndex index =
                DebugIndex.builder()
                        .recordSpan("babble/core/math$ba", "fn$0$clamp", 14, s1)
                        .recordSpan("babble/core/math$ba", "fn$0$clamp", 14, s2)
                        .recordInline(
                                "babble/core/camera$ba$C0$Camera", "m$renderPixel", 1001, chain, s1)
                        .build();

        byte[] bytes = index.toBytes();
        DebugIndex decoded = DebugIndex.read(new ByteArrayInputStream(bytes));
        Assertions.assertEquals(index, decoded);

        DebugIndex.SpanEntry merged = decoded.lookupSpan("babble/core/math$ba", "fn$0$clamp", 14);
        Assertions.assertNotNull(merged);
        Assertions.assertTrue(merged.coarse());
        Assertions.assertEquals(12, merged.column());
        Assertions.assertEquals(24, merged.endColumn());

        DebugIndex.InlineEntry inline =
                decoded.lookupInline("babble/core/camera$ba$C0$Camera", "m$renderPixel", 1001);
        Assertions.assertNotNull(inline);
        Assertions.assertEquals(chain, inline.frames());
        Assertions.assertEquals(14, inline.innermostSpan().line());
        Assertions.assertEquals(12, inline.innermostSpan().column());

        Assertions.assertEquals(
                "babble/core/math$ba",
                DebugIndex.scriptInternalNameOf("babble.core.math$ba$C0$Vec3"));
        Assertions.assertEquals(
                "org/babblelang/generated/Script$7",
                DebugIndex.scriptInternalNameOf("org.babblelang.generated.Script$7$C0$Box"));
        Assertions.assertEquals(
                "babble/core/vec3/module",
                DebugIndex.scriptInternalNameOf("babble.core.vec3.Vec3"));
        Assertions.assertEquals(
                "babble/core/vec3/module",
                DebugIndex.scriptInternalNameOf("babble.core.vec3.Vec3Ba"));
        Assertions.assertEquals(
                "org/babblelang/generated/script_7/module",
                DebugIndex.scriptInternalNameOf("org.babblelang.generated.script_7.Box"));
        Assertions.assertNull(DebugIndex.scriptInternalNameOf("babble.$Implicits"));
        Assertions.assertNull(DebugIndex.scriptInternalNameOf("java.util.ArrayList"));
    }

    @Test
    public void symbolDemanglingMatchesBip062Table() {
        Assertions.assertEquals(
                "<module>",
                BabbleStackTrace.demangleSymbol("babble.core.vec3$ba", "run", "core/vec3.ba", 1));
        Assertions.assertEquals(
                "<module>",
                BabbleStackTrace.demangleSymbol("babble.core.vec3$ba", "run$0", "core/vec3.ba", 1));
        Assertions.assertEquals(
                "clamp",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba", "fn$3$clamp$spec", "core/vec3.ba", 10));
        Assertions.assertEquals(
                "renderPixel.<fn>",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba", "renderPixel$fn$4", "core/vec3.ba", 42));
        Assertions.assertEquals(
                "<fn at core/vec3.ba:42>",
                BabbleStackTrace.demangleSymbol("babble.core.vec3$ba", "fn$4", "core/vec3.ba", 42));
        Assertions.assertEquals(
                "Vec3.init",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba$C0$Vec3", "<init>", "core/vec3.ba", 5));
        Assertions.assertEquals(
                "Vec3.init",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba$C0$Vec3", "$new$1", "core/vec3.ba", 5));
        Assertions.assertEquals(
                "Vec3.init",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba", "cls$0$Vec3", "core/vec3.ba", 5));
        Assertions.assertEquals(
                "Vec3.dot",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba$C0$Vec3", "m$dot$spec", "core/vec3.ba", 12));
        Assertions.assertEquals(
                "Hittable.describe",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.interfaces$ba$I0$Hittable",
                        "bm$describe$spec",
                        "core/interfaces.ba",
                        8));
        Assertions.assertEquals(
                "Config.get",
                BabbleStackTrace.demangleSymbol(
                        "babble.core.vec3$ba$O0$Config", "m$get", "core/vec3.ba", 18));
    }

    @Test
    public void runtimeErrorClassificationCoversE0601ToE0610() {
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_DIV_BY_ZERO,
                RuntimeDiagnosticFormat.classifyCode(new ArithmeticException("/ by zero")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_NULL_DEREF,
                RuntimeDiagnosticFormat.classifyCode(new NullPointerException()));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_INDEX_BOUNDS,
                RuntimeDiagnosticFormat.classifyCode(new ArrayIndexOutOfBoundsException(5)));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_CAST_FAILED,
                RuntimeDiagnosticFormat.classifyCode(
                        new BabbleException("Type error: expected int, got string")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_ASSERT_FAILED,
                RuntimeDiagnosticFormat.classifyCode(new BabbleException("Assertion failed: bad")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_UNCAUGHT_THROW,
                RuntimeDiagnosticFormat.classifyCode(new ThrownException("boom")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_ARITHMETIC_RANGE,
                RuntimeDiagnosticFormat.classifyCode(new IllegalArgumentException("step 0")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_JAVA_EXCEPTION,
                RuntimeDiagnosticFormat.classifyCode(new IllegalStateException("host")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_IMPORT_FAILED,
                RuntimeDiagnosticFormat.classifyCode(
                        new BabbleException("Cannot import x.ba: no such file")));
        Assertions.assertEquals(
                RuntimeDiagnosticFormat.CODE_STACK_OVERFLOW,
                RuntimeDiagnosticFormat.classifyCode(new StackOverflowError()));
    }
}
