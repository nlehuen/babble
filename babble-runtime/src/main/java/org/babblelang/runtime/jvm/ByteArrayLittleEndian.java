package org.babblelang.runtime.jvm;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;

/**
 * Unaligned little-endian multi-byte {@code byte[]} load and store helpers backed by {@link
 * VarHandle} ({@code BIP064-I4}, {@code java.base}-only).
 *
 * <p>On the in-bounds fast path ({@code off >= 0 && off <= buf.length - width}), HotSpot C2 folds
 * the dominating range check and lowers {@code SHORT_LE}/{@code INT_LE}/{@code LONG_LE} to a single
 * unaligned {@code movzwl}/{@code movl}/{@code movq}. On the cold out-of-bounds path, scalar byte
 * accesses preserve exact partial-write mutation and {@code BALOAD}/{@code BASTORE} {@link
 * ArrayIndexOutOfBoundsException} index diagnostics across execution modes ({@code BIP032}).
 */
public final class ByteArrayLittleEndian {
    private static final VarHandle SHORT_LE =
            MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle INT_LE =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle LONG_LE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);
    private static final VarHandle SHORT_BE =
            MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle INT_BE =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);
    private static final VarHandle LONG_BE =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.BIG_ENDIAN);

    private ByteArrayLittleEndian() {}

    public static int getU8(byte[] buf, int off) {
        return buf[off] & 0xFF;
    }

    public static int getI16LE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 2) {
            return (short) SHORT_LE.get(buf, off);
        }
        return (short) ((buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8));
    }

    public static int getI16BE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 2) {
            return (short) SHORT_BE.get(buf, off);
        }
        return (short) (((buf[off] & 0xFF) << 8) | (buf[off + 1] & 0xFF));
    }

    public static int getU16LE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 2) {
            return Short.toUnsignedInt((short) SHORT_LE.get(buf, off));
        }
        return (buf[off] & 0xFF) | ((buf[off + 1] & 0xFF) << 8);
    }

    public static int getU16BE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 2) {
            return Short.toUnsignedInt((short) SHORT_BE.get(buf, off));
        }
        return ((buf[off] & 0xFF) << 8) | (buf[off + 1] & 0xFF);
    }

    public static int getI32LE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 4) {
            return (int) INT_LE.get(buf, off);
        }
        return getU16LE(buf, off) | (getU16LE(buf, off + 2) << 16);
    }

    public static int getI32BE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 4) {
            return (int) INT_BE.get(buf, off);
        }
        return (getU16BE(buf, off) << 16) | getU16BE(buf, off + 2);
    }

    public static long getI64LE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 8) {
            return (long) LONG_LE.get(buf, off);
        }
        long lo = Integer.toUnsignedLong(getI32LE(buf, off));
        long hi = Integer.toUnsignedLong(getI32LE(buf, off + 4));
        return lo | (hi << 32);
    }

    public static long getI64BE(byte[] buf, int off) {
        if (off >= 0 && off <= buf.length - 8) {
            return (long) LONG_BE.get(buf, off);
        }
        long hi = Integer.toUnsignedLong(getI32BE(buf, off));
        long lo = Integer.toUnsignedLong(getI32BE(buf, off + 4));
        return (hi << 32) | lo;
    }

    public static float getF32LE(byte[] buf, int off) {
        return Float.intBitsToFloat(getI32LE(buf, off));
    }

    public static float getF32BE(byte[] buf, int off) {
        return Float.intBitsToFloat(getI32BE(buf, off));
    }

    public static double getF64LE(byte[] buf, int off) {
        return Double.longBitsToDouble(getI64LE(buf, off));
    }

    public static double getF64BE(byte[] buf, int off) {
        return Double.longBitsToDouble(getI64BE(buf, off));
    }

    public static void setI16LE(byte[] dst, int off, int val) {
        if (off >= 0 && off <= dst.length - 2) {
            SHORT_LE.set(dst, off, (short) val);
            return;
        }
        dst[off] = (byte) val;
        dst[off + 1] = (byte) (val >>> 8);
    }

    public static void setI16BE(byte[] dst, int off, int val) {
        if (off >= 0 && off <= dst.length - 2) {
            SHORT_BE.set(dst, off, (short) val);
            return;
        }
        dst[off] = (byte) (val >>> 8);
        dst[off + 1] = (byte) val;
    }

    public static void setI32LE(byte[] dst, int off, int val) {
        if (off >= 0 && off <= dst.length - 4) {
            INT_LE.set(dst, off, val);
            return;
        }
        setI16LE(dst, off, val);
        setI16LE(dst, off + 2, val >>> 16);
    }

    public static void setI32BE(byte[] dst, int off, int val) {
        if (off >= 0 && off <= dst.length - 4) {
            INT_BE.set(dst, off, val);
            return;
        }
        setI16BE(dst, off, val >>> 16);
        setI16BE(dst, off + 2, val);
    }

    public static void setI64LE(byte[] dst, int off, long val) {
        if (off >= 0 && off <= dst.length - 8) {
            LONG_LE.set(dst, off, val);
            return;
        }
        setI32LE(dst, off, (int) val);
        setI32LE(dst, off + 4, (int) (val >>> 32));
    }

    public static void setI64BE(byte[] dst, int off, long val) {
        if (off >= 0 && off <= dst.length - 8) {
            LONG_BE.set(dst, off, val);
            return;
        }
        setI32BE(dst, off, (int) (val >>> 32));
        setI32BE(dst, off + 4, (int) val);
    }

    public static void setF32LE(byte[] dst, int off, float val) {
        setI32LE(dst, off, Float.floatToRawIntBits(val));
    }

    public static void setF32BE(byte[] dst, int off, float val) {
        setI32BE(dst, off, Float.floatToRawIntBits(val));
    }

    public static void setF64LE(byte[] dst, int off, double val) {
        setI64LE(dst, off, Double.doubleToRawLongBits(val));
    }

    public static void setF64BE(byte[] dst, int off, double val) {
        setI64BE(dst, off, Double.doubleToRawLongBits(val));
    }
}
