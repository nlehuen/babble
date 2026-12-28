package org.babblelang.gpu.wgsl;

import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * Immutable descriptor for a compiled WGSL compute shader ({@code BIP092-D2}, {@code BIP092-D11}).
 *
 * <p>Every shader binds its uniform parameters at {@code @group(0) @binding(0)} (padded to a
 * 16-byte multiple) and its storage buffers sequentially at {@code @group(0)
 * @binding(1..storageBufferCount)}.
 */
public record WgslCompiledShader(
        int kernelId,
        String cacheKey,
        String entryPoint,
        String wgslSource,
        int uniformByteSize,
        int storageBufferCount,
        int workgroupSizeX,
        int workgroupSizeY,
        int workgroupSizeZ,
        boolean inPlaceOutput0,
        boolean requiresShaderF16,
        boolean requiresSubgroups) {

    /**
     * WebGPU 1-D workgroup dispatch cap per dimension ({@code maxComputeWorkgroupsPerDimension}).
     */
    public static final int MAX_WORKGROUPS_PER_DIM = 65_535;

    public WgslCompiledShader {
        Objects.requireNonNull(cacheKey, "cacheKey");
        Objects.requireNonNull(entryPoint, "entryPoint");
        Objects.requireNonNull(wgslSource, "wgslSource");
        if (uniformByteSize <= 0 || (uniformByteSize & 15) != 0) {
            throw new IllegalArgumentException(
                    "Uniform buffer size must be a positive multiple of 16 bytes: "
                            + uniformByteSize);
        }
        if (storageBufferCount <= 0) {
            throw new IllegalArgumentException(
                    "Storage buffer count must be positive: " + storageBufferCount);
        }
        if (workgroupSizeX <= 0 || workgroupSizeY <= 0 || workgroupSizeZ <= 0) {
            throw new IllegalArgumentException("Workgroup dimensions must be positive");
        }
    }

    /** UTF-8 encoded WGSL source bytes for Wasm passive data segments and FFM shader modules. */
    public byte[] wgslUtf8() {
        return wgslSource.getBytes(StandardCharsets.UTF_8);
    }

    /** Rounds a raw uniform payload size up to WebGPU's 16-byte struct alignment rule. */
    public static int alignUniformSize(int rawBytes) {
        return Math.max(16, (rawBytes + 15) & ~15);
    }
}
