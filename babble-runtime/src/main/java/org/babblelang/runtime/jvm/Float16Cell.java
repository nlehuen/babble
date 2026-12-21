package org.babblelang.runtime.jvm;

/** An unboxed {@code float16} cell (raw IEEE-754 binary16 bits) for captured variables (BIP033). */
public final class Float16Cell {
    public short value;
    private boolean defined;

    public Float16Cell(short value, boolean defined) {
        this.value = value;
        this.defined = defined;
    }

    public static Float16Cell undefined() {
        return new Float16Cell((short) 0, false);
    }

    public static Float16Cell of(short value) {
        return new Float16Cell(value, true);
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
