package org.babblelang.runtime.jvm.mmap;

import java.io.IOException;
import java.nio.file.Path;

/** Static factories for opening {@link MappedFile} instances ({@code BIP033-D11}). */
public final class MappedFiles {
    private MappedFiles() {}

    public static MappedFile openRead(String path) throws IOException {
        return FfmMappedRegion.openRead(Path.of(path));
    }

    public static MappedFile openRead(Path path) throws IOException {
        return FfmMappedRegion.openRead(path);
    }

    public static MappedFile fromBytes(byte[] bytes) {
        return new HeapByteMappedRegion(bytes);
    }
}
