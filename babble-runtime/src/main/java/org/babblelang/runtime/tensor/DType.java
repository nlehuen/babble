package org.babblelang.runtime.tensor;

/** The 9 valid dense primitive element dtypes of Babble {@link Tensor}s ({@code BIP033-D7}). */
public enum DType {
    BYTE(1, "byte", true, false),
    SHORT(2, "short", true, false),
    INT(4, "int", true, false),
    LONG(8, "long", true, false),
    FLOAT16(2, "float16", false, true),
    BFLOAT16(2, "bfloat16", false, true),
    FLOAT(4, "float", false, true),
    DOUBLE(8, "double", false, true),
    BOOL(1, "bool", false, false);

    private final int byteWidth;
    private final String babbleName;
    private final boolean integral;
    private final boolean floating;

    DType(int byteWidth, String babbleName, boolean integral, boolean floating) {
        this.byteWidth = byteWidth;
        this.babbleName = babbleName;
        this.integral = integral;
        this.floating = floating;
    }

    public int byteWidth() {
        return byteWidth;
    }

    public String babbleName() {
        return babbleName;
    }

    public boolean isIntegral() {
        return integral;
    }

    public boolean isFloating() {
        return floating;
    }

    public static DType fromBabbleName(String name) {
        return switch (name) {
            case "byte" -> BYTE;
            case "short" -> SHORT;
            case "int" -> INT;
            case "long" -> LONG;
            case "float16" -> FLOAT16;
            case "bfloat16" -> BFLOAT16;
            case "float" -> FLOAT;
            case "double" -> DOUBLE;
            case "bool" -> BOOL;
            default -> throw new IllegalArgumentException("Invalid tensor dtype: " + name);
        };
    }
}
