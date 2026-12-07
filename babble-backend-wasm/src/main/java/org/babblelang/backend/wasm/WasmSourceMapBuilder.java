package org.babblelang.backend.wasm;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.babblelang.common.SourceSpan;

/**
 * Pure-Java WebAssembly Source Map v3 ({@code .wasm.map}) encoder with Base64-VLQ mappings ({@code
 * BIP062-D9}).
 *
 * <p>Per the WebAssembly Source Map convention (Chrome/Firefox DevTools, V8, Node {@code
 * --enable-source-maps}), all mappings reside on generated line 0 with generated column equal to
 * the exact 0-based byte offset within the {@code .wasm} binary.
 */
public final class WasmSourceMapBuilder {
    private static final char[] BASE64_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".toCharArray();

    /** Associates a 0-based byte offset in the emitted {@code .wasm} file with a Babble span. */
    public record CodeMapping(int wasmByteOffset, SourceSpan span) {}

    /** Decoded source-map segment (used for verification and tooling). */
    public record DecodedEntry(int wasmByteOffset, int sourceIndex, int line0, int column0) {}

    private WasmSourceMapBuilder() {}

    /**
     * Builds a deterministic Source Map v3 JSON string from {@code mappings}.
     *
     * @param mappings byte-offset to source-span entries captured during {@link WasmWriter}
     * @param sourceTexts optional map of source name to full UTF-8 source text
     * @param embedSourcesContent whether to emit {@code sourcesContent} (opt-out via {@code
     *     --no-embed-sources})
     */
    public static String buildJson(
            List<CodeMapping> mappings,
            Map<String, String> sourceTexts,
            boolean embedSourcesContent) {
        List<CodeMapping> sorted = new ArrayList<>();
        if (mappings != null) {
            for (CodeMapping m : mappings) {
                if (m != null
                        && m.wasmByteOffset() >= 0
                        && m.span() != null
                        && m.span().hasLocation()) {
                    sorted.add(m);
                }
            }
        }
        sorted.sort(Comparator.comparingInt(CodeMapping::wasmByteOffset));

        Map<String, Integer> sourceIndices = new LinkedHashMap<>();
        List<String> sources = new ArrayList<>();
        for (CodeMapping m : sorted) {
            String src = m.span().sourceName();
            if (src == null || src.isEmpty()) {
                src = "<input>";
            }
            if (!sourceIndices.containsKey(src)) {
                sourceIndices.put(src, sources.size());
                sources.add(src);
            }
        }

        StringBuilder vlq = new StringBuilder();
        int prevGenCol = 0;
        int prevSrcIdx = 0;
        int prevLine0 = 0;
        int prevCol0 = 0;
        int lastOffset = -1;
        int lastSrc = -1;
        int lastLine = -1;
        int lastCol = -1;
        boolean first = true;

        for (CodeMapping m : sorted) {
            String src = m.span().sourceName();
            if (src == null || src.isEmpty()) {
                src = "<input>";
            }
            int srcIdx = sourceIndices.get(src);
            int line0 = Math.max(0, m.span().line() - 1);
            int col0 = Math.max(0, m.span().column() - 1);
            int offset = m.wasmByteOffset();
            if (offset == lastOffset) {
                continue;
            }
            if (srcIdx == lastSrc && line0 == lastLine && col0 == lastCol) {
                continue;
            }
            if (!first) {
                vlq.append(',');
            }
            first = false;
            encodeVlq(vlq, offset - prevGenCol);
            encodeVlq(vlq, srcIdx - prevSrcIdx);
            encodeVlq(vlq, line0 - prevLine0);
            encodeVlq(vlq, col0 - prevCol0);
            prevGenCol = offset;
            prevSrcIdx = srcIdx;
            prevLine0 = line0;
            prevCol0 = col0;
            lastOffset = offset;
            lastSrc = srcIdx;
            lastLine = line0;
            lastCol = col0;
        }

        StringBuilder json = new StringBuilder(256 + vlq.length());
        json.append("{\"version\":3,\"sources\":[");
        for (int i = 0; i < sources.size(); i++) {
            if (i > 0) {
                json.append(',');
            }
            appendJsonString(json, sources.get(i));
        }
        json.append(']');
        if (embedSourcesContent) {
            json.append(",\"sourcesContent\":[");
            for (int i = 0; i < sources.size(); i++) {
                if (i > 0) {
                    json.append(',');
                }
                String text = sourceTexts != null ? sourceTexts.get(sources.get(i)) : null;
                if (text == null) {
                    json.append("null");
                } else {
                    appendJsonString(json, text);
                }
            }
            json.append(']');
        }
        json.append(",\"names\":[],\"mappings\":");
        appendJsonString(json, vlq.toString());
        json.append("}\n");
        return json.toString();
    }

    /** Encodes a signed 32-bit integer as Base64-VLQ per Source Map v3 specification. */
    public static void encodeVlq(StringBuilder out, int value) {
        int vlq = value < 0 ? ((-value) << 1) | 1 : (value << 1);
        do {
            int digit = vlq & 0x1F;
            vlq >>>= 5;
            if (vlq > 0) {
                digit |= 0x20;
            }
            out.append(BASE64_CHARS[digit]);
        } while (vlq > 0);
    }

    /** Decodes a single-line Wasm Source Map v3 {@code mappings} string back into entries. */
    public static List<DecodedEntry> decodeMappings(String mappings) {
        List<DecodedEntry> out = new ArrayList<>();
        if (mappings == null || mappings.isEmpty()) {
            return out;
        }
        int genCol = 0;
        int srcIdx = 0;
        int line0 = 0;
        int col0 = 0;
        int pos = 0;
        int len = mappings.length();
        while (pos < len) {
            char c = mappings.charAt(pos);
            if (c == ',' || c == ';') {
                pos++;
                continue;
            }
            int[] nextPos = {pos};
            int dGen = decodeVlq(mappings, nextPos);
            int dSrc = decodeVlq(mappings, nextPos);
            int dLine = decodeVlq(mappings, nextPos);
            int dCol = decodeVlq(mappings, nextPos);
            genCol += dGen;
            srcIdx += dSrc;
            line0 += dLine;
            col0 += dCol;
            out.add(new DecodedEntry(genCol, srcIdx, line0, col0));
            pos = nextPos[0];
            while (pos < len && mappings.charAt(pos) != ',' && mappings.charAt(pos) != ';') {
                // Skip optional 5th name-index VLQ field if present.
                decodeVlq(mappings, nextPos);
                pos = nextPos[0];
            }
        }
        return out;
    }

    private static int decodeVlq(String s, int[] posRef) {
        int result = 0;
        int shift = 0;
        int pos = posRef[0];
        while (pos < s.length()) {
            int digit = base64Value(s.charAt(pos++));
            boolean continuation = (digit & 0x20) != 0;
            result |= (digit & 0x1F) << shift;
            shift += 5;
            if (!continuation) {
                break;
            }
        }
        posRef[0] = pos;
        boolean negative = (result & 1) != 0;
        int mag = result >>> 1;
        return negative ? -mag : mag;
    }

    private static int base64Value(char c) {
        if (c >= 'A' && c <= 'Z') {
            return c - 'A';
        }
        if (c >= 'a' && c <= 'z') {
            return c - 'a' + 26;
        }
        if (c >= '0' && c <= '9') {
            return c - '0' + 52;
        }
        if (c == '+') {
            return 62;
        }
        if (c == '/') {
            return 63;
        }
        throw new IllegalArgumentException("Invalid Base64-VLQ character: " + c);
    }

    static void appendJsonString(StringBuilder sb, String s) {
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(java.util.Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        sb.append('"');
    }
}
