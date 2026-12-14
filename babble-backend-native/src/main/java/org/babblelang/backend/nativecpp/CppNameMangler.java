package org.babblelang.backend.nativecpp;

import java.util.Locale;
import java.util.Set;

/**
 * Deterministic, human-readable C++17 identifier mangling and literal formatting ({@code
 * BIP050-I1}).
 *
 * <p>Avoids C/C++17 keywords, standard macros, and reserved {@code __} / {@code _[A-Z]} identifier
 * patterns while keeping {@code --emit-cpp} output clean and inspectable.
 */
public final class CppNameMangler {
    private static final Set<String> CPP_RESERVED =
            Set.of(
                    "alignas",
                    "alignof",
                    "and",
                    "and_eq",
                    "asm",
                    "auto",
                    "bitand",
                    "bitor",
                    "bool",
                    "break",
                    "case",
                    "catch",
                    "char",
                    "char8_t",
                    "char16_t",
                    "char32_t",
                    "class",
                    "compl",
                    "concept",
                    "const",
                    "consteval",
                    "constexpr",
                    "constinit",
                    "const_cast",
                    "continue",
                    "co_await",
                    "co_return",
                    "co_yield",
                    "decltype",
                    "default",
                    "delete",
                    "do",
                    "double",
                    "dynamic_cast",
                    "else",
                    "enum",
                    "errno",
                    "explicit",
                    "export",
                    "extern",
                    "false",
                    "final",
                    "float",
                    "for",
                    "friend",
                    "goto",
                    "if",
                    "inline",
                    "int",
                    "int8_t",
                    "int16_t",
                    "int32_t",
                    "int64_t",
                    "long",
                    "main",
                    "mutable",
                    "namespace",
                    "new",
                    "noexcept",
                    "not",
                    "not_eq",
                    "NULL",
                    "nullptr",
                    "operator",
                    "or",
                    "or_eq",
                    "override",
                    "private",
                    "protected",
                    "public",
                    "register",
                    "reinterpret_cast",
                    "requires",
                    "return",
                    "short",
                    "signed",
                    "sizeof",
                    "static",
                    "static_assert",
                    "static_cast",
                    "stderr",
                    "stdin",
                    "stdout",
                    "struct",
                    "switch",
                    "template",
                    "this",
                    "thread_local",
                    "throw",
                    "true",
                    "try",
                    "typedef",
                    "typeid",
                    "typename",
                    "uint8_t",
                    "uint16_t",
                    "uint32_t",
                    "uint64_t",
                    "union",
                    "unsigned",
                    "using",
                    "virtual",
                    "void",
                    "volatile",
                    "wchar_t",
                    "while",
                    "xor",
                    "xor_eq",
                    "NAN",
                    "INFINITY",
                    "babble");

    private CppNameMangler() {}

    /** Sanitizes an arbitrary Babble name into a safe C++17 identifier fragment. */
    public static String sanitize(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "anon";
        }
        StringBuilder sb = new StringBuilder(raw.length() + 4);
        boolean prevUnderscore = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                sb.append(c);
                prevUnderscore = false;
            } else if (!prevUnderscore && !sb.isEmpty()) {
                sb.append('_');
                prevUnderscore = true;
            }
        }
        if (sb.isEmpty()) {
            return "anon";
        }
        if (sb.charAt(0) >= '0' && sb.charAt(0) <= '9') {
            sb.insert(0, 'n');
        }
        String res = sb.toString();
        if (CPP_RESERVED.contains(res)) {
            return res + "_";
        }
        return res;
    }

    public static String localVarName(String rawName, int varId) {
        String clean = sanitize(rawName);
        return "v_" + clean + "_" + varId;
    }

    public static String moduleGlobalName(int moduleIndex, String rawName) {
        return "g_m" + moduleIndex + "_" + sanitize(rawName);
    }

    public static String moduleInitName(int moduleIndex) {
        return "m" + moduleIndex + "_init";
    }

    public static String functionCppName(int moduleIndex, int functionId, String babbleName) {
        if (babbleName != null && !babbleName.isEmpty()) {
            return "fn_m" + moduleIndex + "_" + functionId + "_" + sanitize(babbleName);
        }
        return "fn_m" + moduleIndex + "_" + functionId;
    }

    /** Encodes a Java UTF-16 String into WTF-8 bytes (preserving lone surrogates losslessly). */
    public static byte[] encodeWtf8(String value) {
        int n = value.length();
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(n + 4);
        for (int i = 0; i < n; i++) {
            int cp = value.charAt(i);
            if (cp >= 0xD800 && cp <= 0xDBFF && i + 1 < n) {
                int lo = value.charAt(i + 1);
                if (lo >= 0xDC00 && lo <= 0xDFFF) {
                    cp = 0x10000 + (((cp - 0xD800) << 10) | (lo - 0xDC00));
                    i++;
                }
            }
            if (cp < 0x80) {
                out.write(cp);
            } else if (cp < 0x800) {
                out.write(0xC0 | (cp >> 6));
                out.write(0x80 | (cp & 0x3F));
            } else if (cp < 0x10000) {
                out.write(0xE0 | (cp >> 12));
                out.write(0x80 | ((cp >> 6) & 0x3F));
                out.write(0x80 | (cp & 0x3F));
            } else {
                out.write(0xF0 | (cp >> 18));
                out.write(0x80 | ((cp >> 12) & 0x3F));
                out.write(0x80 | ((cp >> 6) & 0x3F));
                out.write(0x80 | (cp & 0x3F));
            }
        }
        return out.toByteArray();
    }

    /** Formats a WTF-8 C string literal escaping control bytes and non-ASCII bytes in octal. */
    public static String formatCStringLiteral(String value) {
        if (value == null) {
            return "nullptr";
        }
        byte[] utf8 = encodeWtf8(value);
        StringBuilder sb = new StringBuilder(utf8.length + 8);
        sb.append('"');
        for (int i = 0; i < utf8.length; i++) {
            int b = utf8[i] & 0xFF;
            switch (b) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (b >= 0x20 && b <= 0x7E) {
                        sb.append((char) b);
                    } else {
                        // Fixed 3-digit octal escape never merges with following hex digits
                        sb.append(String.format(Locale.ROOT, "\\%03o", b));
                    }
                }
            }
        }
        sb.append('"');
        return sb.toString();
    }

    /** Computes exact WTF-8 byte length of a Java String. */
    public static int utf8Length(String value) {
        return encodeWtf8(value).length;
    }

    public static String formatInt32(int v) {
        if (v == Integer.MIN_VALUE) {
            return "(-2147483647 - 1)";
        }
        return Integer.toString(v);
    }

    public static String formatInt64(long v) {
        if (v == Long.MIN_VALUE) {
            return "static_cast<int64_t>(-9223372036854775807LL - 1LL)";
        }
        return "static_cast<int64_t>(" + v + "LL)";
    }

    public static String formatFloat32(float v) {
        if (Float.isNaN(v)) {
            return "NAN";
        }
        if (Float.isInfinite(v)) {
            return v > 0 ? "INFINITY" : "(-INFINITY)";
        }
        if (Float.floatToRawIntBits(v) == 0x80000000) {
            return "(-0.0f)";
        }
        return Float.toHexString(v) + "f";
    }

    public static String formatFloat64(double v) {
        if (Double.isNaN(v)) {
            return "static_cast<double>(NAN)";
        }
        if (Double.isInfinite(v)) {
            return v > 0 ? "static_cast<double>(INFINITY)" : "(-static_cast<double>(INFINITY))";
        }
        if (Double.doubleToRawLongBits(v) == 0x8000000000000000L) {
            return "(-0.0)";
        }
        return Double.toHexString(v);
    }
}
