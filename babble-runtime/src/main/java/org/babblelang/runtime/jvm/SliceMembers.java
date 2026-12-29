package org.babblelang.runtime.jvm;

import java.lang.reflect.Array;

/**
 * Dynamic member dispatch for {@link Slice}, {@link NdSlice}, {@link NdArray}, and 1-D array slice
 * / metadata methods ({@code BIP078-D2}, {@code BIP108-D4}, {@code BIP108-D7}, {@code BIP108-D8}),
 * used by safe-null navigation ({@code ?.}) and fallback dynamic dispatch.
 */
final class SliceMembers {
    private SliceMembers() {}

    static Callable arrayMember(Object array, String name) {
        return switch (name) {
            case "rank" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return 1;
                    };
            case "dim" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 1);
                        Slice.normalizeAxis(intArg(args[0]), 1);
                        return Array.getLength(array);
                    };
            case "shape" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return new int[] {Array.getLength(array)};
                    };
            case "isContiguous" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return Boolean.TRUE;
                    };
            case "asSlice", "asSliceMut", "flattenView", "flattenViewMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return Slice.ofArray(array);
                    };
            case "slice", "sliceMut" ->
                    (rt, args, names, site) ->
                            switch (args.length) {
                                case 0 -> Slice.ofArray(array);
                                case 1 -> {
                                    if (args[0] != null && !(args[0] instanceof Range<?>)) {
                                        yield badArity(name, args.length);
                                    }
                                    yield Slice.ofRangeObj(array, args[0]);
                                }
                                case 2 -> Slice.ofRange(array, intArg(args[0]), intArg(args[1]));
                                default -> badArity(name, args.length);
                            };
            case "sliceAxis", "sliceAxisMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 2);
                        Slice.normalizeAxis(intArg(args[0]), 1);
                        return Slice.ofRangeObj(array, args[1]);
                    };
            case "permute", "permuteMut" ->
                    (rt, args, names, site) -> {
                        int[] perm = intArgs(args);
                        return Slice.ofArray(array).permute(perm);
                    };
            case "reshapeView", "reshapeViewMut" ->
                    (rt, args, names, site) -> Slice.reshapeArrayView(array, intArgs(args));
            case "sliceLen", "sliceLenMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 2);
                        return Slice.ofLen(array, intArg(args[0]), intArg(args[1]));
                    };
            case "splitAt", "splitAtMut" ->
                    (rt, args, names, site) -> {
                        if (args.length == 1) {
                            return Slice.splitArrayAt(array, intArg(args[0]));
                        }
                        checkArity(name, args.length, 2);
                        return Slice.ofArray(array).splitAtAxis(intArg(args[0]), intArg(args[1]));
                    };
            case "chunks", "chunksMut" ->
                    (rt, args, names, site) -> {
                        if (args.length == 1) {
                            return Slice.chunksOfArray(array, intArg(args[0]));
                        }
                        checkArity(name, args.length, 2);
                        return Slice.ofArray(array).chunksAxis(intArg(args[0]), intArg(args[1]));
                    };
            default -> null;
        };
    }

    static Object member(Slice slice, String name) {
        return switch (name) {
            case "rank" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return 1;
                            };
            case "dim" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return slice.dim(intArg(args[0]));
                            };
            case "shape" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.shape();
                            };
            case "isContiguous" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.isContiguous();
                            };
            case "size" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.size();
                            };
            case "get", "at" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return slice.get(intArg(args[0]));
                            };
            case "set" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                slice.set(intArg(args[0]), args[1]);
                                return null;
                            };
            case "asSlice", "asSliceMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice;
                            };
            case "flattenView", "flattenViewMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.flattenView();
                            };
            case "reshapeView", "reshapeViewMut" ->
                    (Callable) (rt, args, names, site) -> slice.reshapeView(intArgs(args));
            case "permute", "permuteMut" ->
                    (Callable) (rt, args, names, site) -> slice.permute(intArgs(args));
            case "slice", "sliceMut" ->
                    (Callable)
                            (rt, args, names, site) ->
                                    switch (args.length) {
                                        case 0 -> slice;
                                        case 1 -> {
                                            if (args[0] != null && !(args[0] instanceof Range<?>)) {
                                                yield badArity(name, args.length);
                                            }
                                            yield slice.subRangeObj(args[0]);
                                        }
                                        case 2 -> slice.subRange(intArg(args[0]), intArg(args[1]));
                                        default -> badArity(name, args.length);
                                    };
            case "sliceAxis", "sliceAxisMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                return slice.sliceAxis(intArg(args[0]), args[1]);
                            };
            case "sliceLen", "sliceLenMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                return slice.subLen(intArg(args[0]), intArg(args[1]));
                            };
            case "splitAt", "splitAtMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 1) {
                                    return slice.splitAt(intArg(args[0]));
                                }
                                checkArity(name, args.length, 2);
                                return slice.splitAtAxis(intArg(args[0]), intArg(args[1]));
                            };
            case "chunks", "chunksMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 1) {
                                    return slice.chunks(intArg(args[0]));
                                }
                                checkArity(name, args.length, 2);
                                return slice.chunksAxis(intArg(args[0]), intArg(args[1]));
                            };
            case "fill" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 1) {
                                    slice.fill(args[0]);
                                } else if (args.length == 2) {
                                    slice.fillRange(intArg(args[1]), slice.length, args[0]);
                                } else if (args.length == 3) {
                                    slice.fillRange(intArg(args[1]), intArg(args[2]), args[0]);
                                } else {
                                    badArity(name, args.length);
                                }
                                return null;
                            };
            case "copyTo" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 1) {
                                    slice.copyTo(args[0]);
                                    return null;
                                }
                                if (args.length < 1 || args.length > 4) {
                                    badArity(name, args.length);
                                }
                                Object dst = args[0];
                                int dstOff = intArg(args[1]);
                                int srcOff = args.length >= 3 ? intArg(args[2]) : 0;
                                int len =
                                        args.length >= 4 ? intArg(args[3]) : slice.length - srcOff;
                                slice.copyTo(dst, dstOff, srcOff, len);
                                return null;
                            };
            case "toArray" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.toArray();
                            };
            case "dot" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                Slice other = (Slice) Values.unwrap(args[0]);
                                if (slice.backing instanceof float[]) {
                                    return Float.valueOf(slice.dotFloat(other));
                                }
                                return Double.valueOf(slice.dotDouble(other));
                            };
            case "scale" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                if (slice.backing instanceof float[]) {
                                    slice.scaleFloat(((Number) args[0]).floatValue());
                                } else {
                                    slice.scaleDouble(((Number) args[0]).doubleValue());
                                }
                                return null;
                            };
            case "axpy" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                Slice x = (Slice) Values.unwrap(args[1]);
                                if (slice.backing instanceof float[]) {
                                    slice.axpyFloat(((Number) args[0]).floatValue(), x);
                                } else {
                                    slice.axpyDouble(((Number) args[0]).doubleValue(), x);
                                }
                                return null;
                            };
            case "gemv" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 4);
                                NdSlice a = (NdSlice) Values.unwrap(args[1]);
                                Slice x = (Slice) Values.unwrap(args[2]);
                                if (slice.backing instanceof float[]) {
                                    slice.gemvFloat(
                                            ((Number) args[0]).floatValue(),
                                            a,
                                            x,
                                            ((Number) args[3]).floatValue());
                                } else {
                                    slice.gemvDouble(
                                            ((Number) args[0]).doubleValue(),
                                            a,
                                            x,
                                            ((Number) args[3]).doubleValue());
                                }
                                return null;
                            };
            case "equals" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return slice.equals(args[0]);
                            };
            case "mismatch" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return slice.mismatch((Slice) Values.unwrap(args[0]));
                            };
            case "hashCode" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.hashCode();
                            };
            case "toString" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return slice.toString();
                            };
            default -> byteSliceMember(slice, name);
        };
    }

    static Object ndSliceMember(NdSlice ns, String name) {
        return switch (name) {
            case "rank" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.rank();
                            };
            case "dim" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return ns.dim(intArg(args[0]));
                            };
            case "shape" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.shape();
                            };
            case "size" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.size();
                            };
            case "isContiguous" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.isContiguous();
                            };
            case "get", "at" -> (Callable) (rt, args, names, site) -> ns.get(intArgs(args));
            case "set" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length < 2) badArity(name, args.length);
                                int[] idx = new int[args.length - 1];
                                for (int i = 0; i < idx.length; i++) idx[i] = intArg(args[i]);
                                return ns.set(idx, args[args.length - 1]);
                            };
            case "asSlice", "asSliceMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns;
                            };
            case "slice", "sliceMut" -> (Callable) (rt, args, names, site) -> ns.sliceMulti(args);
            case "sliceAxis", "sliceAxisMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                return ns.sliceAxis(intArg(args[0]), args[1]);
                            };
            case "select", "selectMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                return ns.select(intArg(args[0]), intArg(args[1]));
                            };
            case "transpose", "transposeMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 0) return ns.transpose();
                                checkArity(name, args.length, 2);
                                return ns.transpose(intArg(args[0]), intArg(args[1]));
                            };
            case "permute", "permuteMut" ->
                    (Callable) (rt, args, names, site) -> ns.permute(intArgs(args));
            case "flattenView", "flattenViewMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.flattenView();
                            };
            case "reshapeView", "reshapeViewMut" ->
                    (Callable) (rt, args, names, site) -> ns.reshapeView(intArgs(args));
            case "splitAt", "splitAtMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 1) return ns.splitAt(intArg(args[0]));
                                checkArity(name, args.length, 2);
                                return ns.splitAtAxis(intArg(args[0]), intArg(args[1]));
                            };
            case "chunks", "chunksMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                if (args.length == 1) return ns.chunks(intArg(args[0]));
                                checkArity(name, args.length, 2);
                                return ns.chunksAxis(intArg(args[0]), intArg(args[1]));
                            };
            case "fill" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                ns.fill(args[0]);
                                return null;
                            };
            case "copyTo" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                ns.copyTo(args[0]);
                                return null;
                            };
            case "toArray" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.toArray();
                            };
            case "scale" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                if (ns.backing instanceof float[]) {
                                    ns.scaleFloat(((Number) args[0]).floatValue());
                                } else {
                                    ns.scaleDouble(((Number) args[0]).doubleValue());
                                }
                                return null;
                            };
            case "axpy" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 2);
                                NdSlice x = (NdSlice) Values.unwrap(args[1]);
                                if (ns.backing instanceof float[]) {
                                    ns.axpyFloat(((Number) args[0]).floatValue(), x);
                                } else {
                                    ns.axpyDouble(((Number) args[0]).doubleValue(), x);
                                }
                                return null;
                            };
            case "ger" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 3);
                                Slice x = (Slice) Values.unwrap(args[1]);
                                Slice y = (Slice) Values.unwrap(args[2]);
                                if (ns.backing instanceof float[]) {
                                    ns.gerFloat(((Number) args[0]).floatValue(), x, y);
                                } else {
                                    ns.gerDouble(((Number) args[0]).doubleValue(), x, y);
                                }
                                return null;
                            };
            case "gemm" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 4);
                                NdSlice a = (NdSlice) Values.unwrap(args[1]);
                                NdSlice b = (NdSlice) Values.unwrap(args[2]);
                                if (ns.backing instanceof float[]) {
                                    ns.gemmFloat(
                                            ((Number) args[0]).floatValue(),
                                            a,
                                            b,
                                            ((Number) args[3]).floatValue());
                                } else {
                                    ns.gemmDouble(
                                            ((Number) args[0]).doubleValue(),
                                            a,
                                            b,
                                            ((Number) args[3]).doubleValue());
                                }
                                return null;
                            };
            case "equals" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return ns.equals(args[0]);
                            };
            case "hashCode" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.hashCode();
                            };
            case "toString" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return ns.toString();
                            };
            default -> throw new BabbleException("Unknown slice member: " + name);
        };
    }

    static Object ndArrayMember(NdArray nd, String name) {
        if ("copyOf".equals(name)) {
            return (Callable)
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return nd.copyOf();
                    };
        }
        if ("equals".equals(name)) {
            return (Callable)
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 1);
                        return nd.equals(args[0]);
                    };
        }
        if ("hashCode".equals(name)) {
            return (Callable)
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return nd.hashCode();
                    };
        }
        if ("toString".equals(name)) {
            return (Callable)
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return nd.toString();
                    };
        }
        return switch (name) {
            case "rank",
                    "dim",
                    "shape",
                    "size",
                    "isContiguous",
                    "get",
                    "at",
                    "set",
                    "asSlice",
                    "asSliceMut",
                    "slice",
                    "sliceMut",
                    "sliceAxis",
                    "sliceAxisMut",
                    "select",
                    "selectMut",
                    "transpose",
                    "transposeMut",
                    "permute",
                    "permuteMut",
                    "flattenView",
                    "flattenViewMut",
                    "reshapeView",
                    "reshapeViewMut",
                    "splitAt",
                    "splitAtMut",
                    "chunks",
                    "chunksMut",
                    "fill",
                    "copyTo" ->
                    ndSliceMember(nd.asSlice(), name);
            default -> throw new BabbleException("Unknown array member: " + name);
        };
    }

    private static Callable byteSliceMember(Slice slice, String name) {
        if (!(slice.backing instanceof byte[])) {
            throw new BabbleException("Unknown slice member: " + name);
        }
        return switch (name) {
            case "getU8" -> unaryInt(name, slice::getU8);
            case "getU16LE" -> unaryInt(name, slice::getU16LE);
            case "getU16BE" -> unaryInt(name, slice::getU16BE);
            case "getI16LE" -> unaryObj(name, slice::getI16LE);
            case "getI16BE" -> unaryObj(name, slice::getI16BE);
            case "getI32LE" -> unaryInt(name, slice::getI32LE);
            case "getI32BE" -> unaryInt(name, slice::getI32BE);
            case "getI64LE" -> unaryObj(name, slice::getI64LE);
            case "getI64BE" -> unaryObj(name, slice::getI64BE);
            case "getF32LE" -> unaryObj(name, slice::getF32LE);
            case "getF32BE" -> unaryObj(name, slice::getF32BE);
            case "getF64LE" -> unaryObj(name, slice::getF64LE);
            case "getF64BE" -> unaryObj(name, slice::getF64BE);
            case "setI16LE" ->
                    binaryVoid(name, (o, v) -> slice.setI16LE(o, ((Number) v).shortValue()));
            case "setI16BE" ->
                    binaryVoid(name, (o, v) -> slice.setI16BE(o, ((Number) v).shortValue()));
            case "setI32LE" ->
                    binaryVoid(name, (o, v) -> slice.setI32LE(o, ((Number) v).intValue()));
            case "setI32BE" ->
                    binaryVoid(name, (o, v) -> slice.setI32BE(o, ((Number) v).intValue()));
            case "setI64LE" ->
                    binaryVoid(name, (o, v) -> slice.setI64LE(o, ((Number) v).longValue()));
            case "setI64BE" ->
                    binaryVoid(name, (o, v) -> slice.setI64BE(o, ((Number) v).longValue()));
            case "setF32LE" ->
                    binaryVoid(name, (o, v) -> slice.setF32LE(o, ((Number) v).floatValue()));
            case "setF32BE" ->
                    binaryVoid(name, (o, v) -> slice.setF32BE(o, ((Number) v).floatValue()));
            case "setF64LE" ->
                    binaryVoid(name, (o, v) -> slice.setF64LE(o, ((Number) v).doubleValue()));
            case "setF64BE" ->
                    binaryVoid(name, (o, v) -> slice.setF64BE(o, ((Number) v).doubleValue()));
            default -> throw new BabbleException("Unknown slice member: " + name);
        };
    }

    @FunctionalInterface
    private interface IntFn {
        int apply(int off);
    }

    @FunctionalInterface
    private interface ObjFn {
        Object apply(int off);
    }

    @FunctionalInterface
    private interface BiVoidFn {
        void apply(int off, Object val);
    }

    private static Callable unaryInt(String name, IntFn fn) {
        return (rt, args, names, site) -> {
            checkArity(name, args.length, 1);
            return fn.apply(intArg(args[0]));
        };
    }

    private static Callable unaryObj(String name, ObjFn fn) {
        return (rt, args, names, site) -> {
            checkArity(name, args.length, 1);
            return fn.apply(intArg(args[0]));
        };
    }

    private static Callable binaryVoid(String name, BiVoidFn fn) {
        return (rt, args, names, site) -> {
            checkArity(name, args.length, 2);
            fn.apply(intArg(args[0]), args[1]);
            return null;
        };
    }

    private static int intArg(Object o) {
        return ((Number) o).intValue();
    }

    private static int[] intArgs(Object[] args) {
        int[] out = new int[args.length];
        for (int i = 0; i < args.length; i++) {
            out[i] = intArg(args[i]);
        }
        return out;
    }

    private static void checkArity(String name, int actual, int expected) {
        if (actual != expected) {
            badArity(name, actual);
        }
    }

    private static Object badArity(String name, int actual) {
        throw new BabbleException(name + "() invalid argument count: " + actual);
    }
}
