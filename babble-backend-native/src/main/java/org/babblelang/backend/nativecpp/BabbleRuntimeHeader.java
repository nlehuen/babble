package org.babblelang.backend.nativecpp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Assembles the modular C++17 runtime header slices under {@code
 * /org/babblelang/runtime/nativecpp/rt_*.hpp} into one self-contained {@code babble_rt.hpp} header
 * for native builds and {@code --emit-cpp} source inspection ({@code BIP050-I1}, {@code
 * BIP050-I2}).
 */
public final class BabbleRuntimeHeader {
    private static final List<String> HEADER_PARTS =
            List.of(
                    "/org/babblelang/runtime/nativecpp/rt_01_platform_memory.hpp",
                    "/org/babblelang/runtime/nativecpp/rt_02_string_eh.hpp",
                    "/org/babblelang/runtime/nativecpp/rt_03_boxes_arrays_tuples_ranges.hpp",
                    "/org/babblelang/runtime/nativecpp/rt_04_collections_callables_math.hpp",
                    "/org/babblelang/runtime/nativecpp/rt_05_parallel_ffi_pal.hpp");

    private static volatile String cachedHeader;

    private BabbleRuntimeHeader() {}

    /** Returns the assembled self-contained {@code babble_rt.hpp} C++17 header text. */
    public static String load() throws IOException {
        String cur = cachedHeader;
        if (cur != null) {
            return cur;
        }
        StringBuilder sb = new StringBuilder(65536);
        sb.append("#pragma once\n");
        sb.append("// Babble Native C++17 Runtime Header (BIP050-I1, BIP050-I2)\n");
        sb.append("// Assembled from modular runtime headers (rt_01..rt_04).\n\n");
        for (String resource : HEADER_PARTS) {
            try (InputStream in = BabbleRuntimeHeader.class.getResourceAsStream(resource)) {
                if (in == null) {
                    throw new IOException("Missing runtime header slice: " + resource);
                }
                String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                for (String line : text.split("\n", -1)) {
                    if (line.trim().equals("#pragma once")) {
                        continue;
                    }
                    sb.append(line).append('\n');
                }
                sb.append('\n');
            }
        }
        String assembled = sb.toString();
        cachedHeader = assembled;
        return assembled;
    }
}
