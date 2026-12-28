package org.babblelang.gpu.wgsl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure-Java, zero-dependency static WGSL compute shader validator ({@code BIP092-D12}, {@code
 * BIP092-I1}).
 *
 * <p>Enforces WebGPU 1.0 WGSL lexical, structural, binding, uniform-layout, workgroup-memory, and
 * compute entry-point invariants on every generated shader unconditionally in unit tests (in
 * addition to native Naga / Chromium Tint validation when available).
 */
public final class WgslValidator {

    private static final int MAX_WORKGROUP_INVOCATIONS = 256;
    private static final int MAX_WORKGROUP_STORAGE_BYTES = 16_384;

    private static final Set<String> ALLOWED_ENABLES = Set.of("f16", "subgroups");

    private static final Pattern ENABLE_DECL =
            Pattern.compile("^\\s*enable\\s+([A-Za-z0-9_]+)\\s*;\\s*$");
    private static final Pattern STRUCT_HEADER =
            Pattern.compile("struct\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\{([^}]*)\\}", Pattern.DOTALL);
    private static final Pattern STRUCT_FIELD =
            Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\s*:\\s*([^,\\n]+)\\s*,?");
    private static final Pattern BINDING_DECL =
            Pattern.compile(
                    "@group\\((\\d+)\\)\\s*@binding\\((\\d+)\\)\\s*var<([^>]+)>\\s*([A-Za-z_][A-Za-z0-9_]*)\\s*:\\s*([^;]+);");
    private static final Pattern WORKGROUP_VAR =
            Pattern.compile(
                    "var<workgroup>\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*:\\s*array<\\s*([A-Za-z0-9_<>]+)\\s*,\\s*(\\d+)\\s*>\\s*;");
    private static final Pattern CONST_NAN_INF_BITCAST =
            Pattern.compile("bitcast<f32>\\s*\\(\\s*0x[7F]F[8-9A-Fa-f][0-9A-Fa-f]{5}u?\\s*\\)");
    private static final Pattern COMPUTE_ATTR =
            Pattern.compile(
                    "@compute\\s+@workgroup_size\\(\\s*(\\d+)(?:\\s*,\\s*(\\d+)(?:\\s*,\\s*(\\d+))?)?\\s*\\)\\s*fn\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*\\(");
    private static final Pattern SIGNED_SHIFT_RHS =
            Pattern.compile("(<<|>>)\\s*(-\\d+|i32\\s*\\()");

    private WgslValidator() {}

    /**
     * Validates a {@link WgslCompiledShader} against WebGPU 1.0 WGSL rules and its declared
     * descriptor metadata, throwing {@link IllegalArgumentException} on any violation.
     */
    public static void validate(WgslCompiledShader shader) {
        List<String> errors = findErrors(shader);
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(
                    "Invalid WGSL in shader '"
                            + shader.cacheKey()
                            + "' (kernelId="
                            + shader.kernelId()
                            + "):\n - "
                            + String.join("\n - ", errors));
        }
    }

    /** Returns all static WGSL validation errors for {@code shader} (empty list if valid). */
    public static List<String> findErrors(WgslCompiledShader shader) {
        List<String> errors = new ArrayList<>();
        String src = stripLineComments(shader.wgslSource());
        if (src.isBlank()) {
            errors.add("WGSL source is empty");
            return errors;
        }

        checkBalancedDelimiters(src, errors);
        Set<String> enabledExtensions = checkEnableDirectives(src, errors);
        if (shader.requiresShaderF16() && !enabledExtensions.contains("f16")) {
            errors.add("Shader metadata requiresShaderF16=true, but missing 'enable f16;'");
        }
        if (!shader.requiresShaderF16() && enabledExtensions.contains("f16")) {
            errors.add("Shader enables 'f16' without requiresShaderF16=true");
        }
        if (shader.requiresSubgroups() && !enabledExtensions.contains("subgroups")) {
            errors.add("Shader metadata requiresSubgroups=true, but missing 'enable subgroups;'");
        }

        Map<String, Integer> structSizes =
                parseAndCheckUniformStructs(src, enabledExtensions, errors);
        checkBindings(src, shader, structSizes, enabledExtensions, errors);
        checkWorkgroupStorage(src, enabledExtensions, errors);
        checkComputeEntryPoint(src, shader, errors);
        checkShiftLiterals(src, errors);
        Matcher nanM = CONST_NAN_INF_BITCAST.matcher(src);
        if (nanM.find()) {
            errors.add("WGSL forbids compile-time constant NaN/Inf bitcast: " + nanM.group());
        }
        return errors;
    }

    private static String stripLineComments(String wgsl) {
        StringBuilder sb = new StringBuilder(wgsl.length());
        for (String line : wgsl.split("\n", -1)) {
            int c = line.indexOf("//");
            sb.append(c >= 0 ? line.substring(0, c) : line).append('\n');
        }
        return sb.toString();
    }

    private static void checkBalancedDelimiters(String src, List<String> errors) {
        Deque<Character> stack = new ArrayDeque<>();
        for (int i = 0; i < src.length(); i++) {
            char ch = src.charAt(i);
            if (ch == '{' || ch == '(' || ch == '[') {
                stack.push(ch);
            } else if (ch == '}' || ch == ')' || ch == ']') {
                char expected = ch == '}' ? '{' : (ch == ')' ? '(' : '[');
                if (stack.isEmpty() || stack.pop() != expected) {
                    errors.add("Unbalanced delimiter '" + ch + "' at char offset " + i);
                    return;
                }
            }
        }
        if (!stack.isEmpty()) {
            errors.add("Unclosed delimiter '" + stack.peek() + "' at end of shader");
        }
    }

    private static Set<String> checkEnableDirectives(String src, List<String> errors) {
        Set<String> enables = new HashSet<>();
        boolean sawNonEnableDecl = false;
        for (String line : src.split("\n")) {
            String trimmed = line.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            Matcher m = ENABLE_DECL.matcher(trimmed);
            if (m.matches()) {
                if (sawNonEnableDecl) {
                    errors.add(
                            "'enable' directive must appear before all WGSL declarations: "
                                    + trimmed);
                }
                String ext = m.group(1);
                if (!ALLOWED_ENABLES.contains(ext)) {
                    errors.add("Unsupported WGSL enable extension: " + ext);
                }
                enables.add(ext);
            } else {
                sawNonEnableDecl = true;
            }
        }
        return enables;
    }

    private static Map<String, Integer> parseAndCheckUniformStructs(
            String src, Set<String> enables, List<String> errors) {
        Map<String, Integer> structSizes = new HashMap<>();
        Matcher sm = STRUCT_HEADER.matcher(src);
        while (sm.find()) {
            String name = sm.group(1);
            String body = sm.group(2);
            int offset = 0;
            int maxAlign = 1;
            int fieldCount = 0;
            Matcher fm = STRUCT_FIELD.matcher(body);
            while (fm.find()) {
                String fieldName = fm.group(1);
                String typeName = fm.group(2).trim();
                fieldCount++;
                if (typeName.startsWith("array<")) {
                    // WebGPU uniform address-space rule: array element stride must be >= 16 bytes
                    if (!typeName.contains("vec4<")) {
                        errors.add(
                                "Struct '"
                                        + name
                                        + "' field '"
                                        + fieldName
                                        + "' uses non-16B-aligned array type '"
                                        + typeName
                                        + "' (forbidden in WGSL uniform buffers)");
                    }
                }
                int[] sizeAlign = scalarOrVecSizeAlign(typeName, enables);
                if (sizeAlign == null) {
                    errors.add(
                            "Unsupported struct field type '"
                                    + typeName
                                    + "' on "
                                    + name
                                    + "."
                                    + fieldName);
                    continue;
                }
                int size = sizeAlign[0];
                int align = sizeAlign[1];
                if (align > maxAlign) {
                    maxAlign = align;
                }
                offset = (offset + align - 1) & ~(align - 1);
                offset += size;
            }
            if (fieldCount == 0) {
                errors.add("Empty WGSL struct: " + name);
            }
            int totalSize = (offset + maxAlign - 1) & ~(maxAlign - 1);
            structSizes.put(name, totalSize);
        }
        return structSizes;
    }

    private static int[] scalarOrVecSizeAlign(String typeName, Set<String> enables) {
        return switch (typeName) {
            case "u32", "i32", "f32" -> new int[] {4, 4};
            case "f16" -> enables.contains("f16") ? new int[] {2, 2} : null;
            case "vec2<u32>", "vec2<i32>", "vec2<f32>" -> new int[] {8, 8};
            case "vec4<u32>", "vec4<i32>", "vec4<f32>" -> new int[] {16, 16};
            default -> null;
        };
    }

    private static void checkBindings(
            String src,
            WgslCompiledShader shader,
            Map<String, Integer> structSizes,
            Set<String> enables,
            List<String> errors) {
        Matcher bm = BINDING_DECL.matcher(src);
        Set<Integer> seenBindings = new HashSet<>();
        int storageCount = 0;
        boolean hasUniform0 = false;
        while (bm.find()) {
            int group = Integer.parseInt(bm.group(1));
            int binding = Integer.parseInt(bm.group(2));
            String addrSpace = bm.group(3).replaceAll("\\s+", "");
            String varName = bm.group(4);
            String varType = bm.group(5).trim();
            if (group != 0) {
                errors.add("Expected @group(0) on '" + varName + "', got @group(" + group + ")");
            }
            if (!seenBindings.add(binding)) {
                errors.add("Duplicate @binding(" + binding + ") in WGSL shader");
            }
            if ("uniform".equals(addrSpace)) {
                if (binding != 0) {
                    errors.add("Uniform buffer '" + varName + "' must use @binding(0)");
                }
                hasUniform0 = true;
                Integer sz = structSizes.get(varType);
                if (sz == null) {
                    errors.add(
                            "Uniform buffer '"
                                    + varName
                                    + "' references unknown struct "
                                    + varType);
                } else {
                    int aligned = WgslCompiledShader.alignUniformSize(sz);
                    if (aligned != shader.uniformByteSize()) {
                        errors.add(
                                "Uniform struct '"
                                        + varType
                                        + "' aligned size ("
                                        + aligned
                                        + " B, raw "
                                        + sz
                                        + " B) mismatches descriptor uniformByteSize ("
                                        + shader.uniformByteSize()
                                        + " B)");
                    }
                }
            } else if ("storage,read".equals(addrSpace) || "storage,read_write".equals(addrSpace)) {
                storageCount++;
                if (binding < 1) {
                    errors.add("Storage buffer '" + varName + "' must have @binding >= 1");
                }
                if (varType.contains("f16") && !enables.contains("f16")) {
                    errors.add("Storage buffer '" + varName + "' uses f16 without 'enable f16;'");
                }
            } else {
                errors.add("Unsupported var<" + addrSpace + "> on binding '" + varName + "'");
            }
        }
        if (!hasUniform0) {
            errors.add("Missing @group(0) @binding(0) var<uniform> declaration");
        }
        if (storageCount != shader.storageBufferCount()) {
            errors.add(
                    "Storage buffer declaration count ("
                            + storageCount
                            + ") mismatches descriptor storageBufferCount ("
                            + shader.storageBufferCount()
                            + ")");
        }
        for (int b = 0; b <= storageCount; b++) {
            if (!seenBindings.contains(b)) {
                errors.add("Non-contiguous @binding indices: missing @binding(" + b + ")");
            }
        }
    }

    private static void checkWorkgroupStorage(
            String src, Set<String> enables, List<String> errors) {
        Matcher wm = WORKGROUP_VAR.matcher(src);
        int totalBytes = 0;
        while (wm.find()) {
            String elemType = wm.group(2);
            int count = Integer.parseInt(wm.group(3));
            int elemBytes =
                    switch (elemType) {
                        case "f32", "u32", "i32" -> 4;
                        case "f16" -> enables.contains("f16") ? 2 : -1;
                        case "vec2<f32>", "vec2<u32>", "vec2<i32>" -> 8;
                        case "vec4<f32>", "vec4<u32>", "vec4<i32>" -> 16;
                        default -> -1;
                    };
            if (elemBytes < 0) {
                errors.add("Unsupported var<workgroup> element type: " + elemType);
            } else {
                totalBytes += elemBytes * count;
            }
        }
        if (totalBytes > MAX_WORKGROUP_STORAGE_BYTES) {
            errors.add(
                    "Total var<workgroup> memory ("
                            + totalBytes
                            + " B) exceeds WebGPU 16 KiB limit ("
                            + MAX_WORKGROUP_STORAGE_BYTES
                            + " B)");
        }
    }

    private static void checkComputeEntryPoint(
            String src, WgslCompiledShader shader, List<String> errors) {
        Matcher cm = COMPUTE_ATTR.matcher(src);
        boolean found = false;
        while (cm.find()) {
            int x = Integer.parseInt(cm.group(1));
            int y = cm.group(2) != null ? Integer.parseInt(cm.group(2)) : 1;
            int z = cm.group(3) != null ? Integer.parseInt(cm.group(3)) : 1;
            String fnName = cm.group(4);
            if (fnName.equals(shader.entryPoint())) {
                found = true;
                if (x != shader.workgroupSizeX()
                        || y != shader.workgroupSizeY()
                        || z != shader.workgroupSizeZ()) {
                    errors.add(
                            "@workgroup_size("
                                    + x
                                    + ", "
                                    + y
                                    + ", "
                                    + z
                                    + ") mismatches descriptor ("
                                    + shader.workgroupSizeX()
                                    + ", "
                                    + shader.workgroupSizeY()
                                    + ", "
                                    + shader.workgroupSizeZ()
                                    + ")");
                }
                if ((long) x * y * z > MAX_WORKGROUP_INVOCATIONS) {
                    errors.add(
                            "Total workgroup invocations ("
                                    + ((long) x * y * z)
                                    + ") exceeds WebGPU portable limit (256)");
                }
            }
        }
        if (!found) {
            errors.add("Missing @compute entry point fn " + shader.entryPoint() + "(...)");
        }
    }

    private static void checkShiftLiterals(String src, List<String> errors) {
        Matcher sm = SIGNED_SHIFT_RHS.matcher(src);
        if (sm.find()) {
            errors.add(
                    "WGSL bit-shift RHS must be unsigned u32, found signed expression: "
                            + sm.group());
        }
    }
}
