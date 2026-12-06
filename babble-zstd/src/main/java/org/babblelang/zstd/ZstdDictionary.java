package org.babblelang.zstd;

import org.babblelang.runtime.jvm.Callable;
import org.babblelang.runtime.jvm.Members;

/**
 * Immutable raw or RFC 8878 §5 formatted Zstandard dictionary ({@code zstd.Dictionary}, {@code
 * BIP060-D6}).
 */
public final class ZstdDictionary {
    private final Object babbleHandle;
    private final int id;
    private final boolean formatted;
    private final int contentSize;

    ZstdDictionary(Object babbleHandle) {
        this.babbleHandle = babbleHandle;
        this.id = ((Number) BabbleZstd.invokeMethod(babbleHandle, "id")).intValue();
        this.formatted = Boolean.TRUE.equals(BabbleZstd.invokeMethod(babbleHandle, "isFormatted"));
        this.contentSize =
                ((Number) BabbleZstd.invokeMethod(babbleHandle, "contentSize")).intValue();
    }

    Object handle() {
        return babbleHandle;
    }

    public int id() {
        return id;
    }

    public boolean isFormatted() {
        return formatted;
    }

    public int contentSize() {
        return contentSize;
    }

    static Object unwrap(ZstdDictionary dict) {
        return dict != null ? dict.babbleHandle : null;
    }

    static Callable selectMethod(Object target, String name) {
        return (Callable) Members.select(target, name, "Dictionary");
    }
}
