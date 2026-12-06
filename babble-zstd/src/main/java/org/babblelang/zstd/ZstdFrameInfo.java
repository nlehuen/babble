package org.babblelang.zstd;

/**
 * Metadata parsed from the header of a Zstandard or skippable frame ({@code zstd.FrameInfo}, {@code
 * BIP060-D3}).
 */
public record ZstdFrameInfo(
        String kind,
        long skippableSize,
        long windowSize,
        Long contentSize,
        boolean hasChecksum,
        int dictId,
        int headerSize) {

    public boolean isStandard() {
        return "STANDARD".equals(kind);
    }

    public boolean isSkippable() {
        return "SKIPPABLE".equals(kind);
    }
}
