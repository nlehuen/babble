package org.babblelang.runtime.jvm;

/** An unboxed {@code bfloat16} cell (raw bfloat16 bits) for captured variables (BIP033). */
public final class BFloat16Cell {
    public short value;
    private boolean defined;

    public BFloat16Cell(short value, boolean defined) {
        this.value = value;
        this.defined = defined;
    }

    public static BFloat16Cell undefined() {
        return new BFloat16Cell((short) 0, false);
    }

    public static BFloat16Cell of(short value) {
        return new BFloat16Cell(value, true);
    }

    public short read(String name) {
        if (!defined) {
            throw new BabbleException("Name used before definition: " + name);
        }
        return value;
    }

    public short define(short value) {
        this.value = value;
        this.defined = true;
        return value;
    }

    public short assign(short value, String name) {
        if (!defined) {
            throw new BabbleException("Name used before definition: " + name);
        }
        this.value = value;
        return value;
    }
}
