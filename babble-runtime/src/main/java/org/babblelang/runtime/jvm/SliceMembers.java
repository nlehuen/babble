package org.babblelang.runtime.jvm;

/**
 * Dynamic member dispatch for {@link Slice} and array slice-creation methods ({@code BIP078-D2}),
 * used by safe-null navigation ({@code ?.}) and fallback dynamic dispatch.
 */
final class SliceMembers {
    private SliceMembers() {}

    static Callable arrayMember(Object array, String name) {
        return switch (name) {
            case "asSlice", "asSliceMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 0);
                        return Slice.ofArray(array);
                    };
            case "slice", "sliceMut" ->
                    (rt, args, names, site) ->
                            switch (args.length) {
                                case 0 -> Slice.ofArray(array);
                                case 2 -> Slice.ofRange(array, intArg(args[0]), intArg(args[1]));
                                default -> badArity(name, args.length);
                            };
            case "sliceLen", "sliceLenMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 2);
                        return Slice.ofLen(array, intArg(args[0]), intArg(args[1]));
                    };
            case "splitAt", "splitAtMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 1);
                        return Slice.splitArrayAt(array, intArg(args[0]));
                    };
            case "chunks", "chunksMut" ->
                    (rt, args, names, site) -> {
                        checkArity(name, args.length, 1);
                        return Slice.chunksOfArray(array, intArg(args[0]));
                    };
            default -> null;
        };
    }

    static Object member(Slice slice, String name) {
        return switch (name) {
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
            case "slice", "sliceMut" ->
                    (Callable)
                            (rt, args, names, site) ->
                                    switch (args.length) {
                                        case 0 -> slice;
                                        case 2 -> slice.subRange(intArg(args[0]), intArg(args[1]));
                                        default -> badArity(name, args.length);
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
                                checkArity(name, args.length, 1);
                                return slice.splitAt(intArg(args[0]));
                            };
            case "chunks", "chunksMut" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return slice.chunks(intArg(args[0]));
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

    /**
     * The members of an {@link NdArray} or {@link NdSlice} that have no {@code SeqCallPlan}: every
     * other rank-N method is resolved statically ({@code BIP108-D4}).
     */
    static Object ndMember(Object seq, String name) {
        return switch (name) {
            case "equals" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 1);
                                return seq.equals(args[0]);
                            };
            case "hashCode" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return seq.hashCode();
                            };
            case "toString" ->
                    (Callable)
                            (rt, args, names, site) -> {
                                checkArity(name, args.length, 0);
                                return seq.toString();
                            };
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

    private static void checkArity(String name, int actual, int expected) {
        if (actual != expected) {
            badArity(name, actual);
        }
    }

    private static Object badArity(String name, int actual) {
        throw new BabbleException(name + "() invalid argument count: " + actual);
    }
}
