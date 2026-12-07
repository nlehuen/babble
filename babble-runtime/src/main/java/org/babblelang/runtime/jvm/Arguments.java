package org.babblelang.runtime.jvm;

import java.util.List;

/**
 * The single implementation of the argument binding rules, used by the interpreter and by compiled
 * function prologues.
 *
 * <p>Under {@code BIP021-D23}, a positional argument may follow named ones only while each named
 * argument before it is in its own positional slot. Passing a parameter both by position and by
 * name, or twice by name, is rejected as {@code Parameter given twice}. Parameters at or after
 * {@code keywordOnlyStart} are only bound by name when names are present; calls already lowered
 * positionally by the front end ({@code names == null}, {@code BIP021-D4}) pass every slot in
 * parameter order with {@link #MISSING} for omitted optional parameters.
 */
public final class Arguments {
    /** What {@link Binder#take} returns when no argument matches the parameter. */
    public static final Object MISSING =
            new Object() {
                @Override
                public String toString() {
                    return "MISSING";
                }
            };

    /** Shared argument array for calls without arguments. */
    public static final Object[] NONE = new Object[0];

    private Arguments() {}

    public static Binder binder(String[] parameters, Object[] args, String[] names) {
        return new Binder(parameters, parameters.length, -1, false, args, names);
    }

    public static Binder binder(
            String[] parameters, int keywordOnlyStart, Object[] args, String[] names) {
        return new Binder(parameters, keywordOnlyStart, -1, false, args, names);
    }

    public static Binder binder(
            String[] parameters,
            int keywordOnlyStart,
            int restIndex,
            Object[] args,
            String[] names) {
        return new Binder(parameters, keywordOnlyStart, restIndex, false, args, names);
    }

    /** Argument binder packing trailing positional args into a {@link Tuple} ({@code BIP059}). */
    public static Binder binderPackRest(
            String[] parameters,
            int keywordOnlyStart,
            int packRestIndex,
            Object[] args,
            String[] names) {
        return new Binder(parameters, keywordOnlyStart, packRestIndex, true, args, names);
    }

    /** The error of a parameter without a default that no argument matched. */
    public static BabbleException missing(String parameter) {
        return new BabbleException("Missing parameter: " + parameter);
    }

    /** Throws {@link #missing} if {@code value} is {@link #MISSING}. */
    public static void require(Object value, String parameter) {
        if (value == MISSING) {
            throw missing(parameter);
        }
    }

    /** Rejects leftover arguments when {@code binder} is non-null. */
    public static void rejectLeftovers(Binder binder) {
        if (binder != null) {
            binder.rejectLeftovers();
        }
    }

    /**
     * Maps an interface bridge's ordinal optional-parameter mask ({@code ifaceMask}, ordered by
     * {@code ifaceOptionals}) into an implementation method's ordinal optional-parameter mask
     * ({@code targetOptionals}), setting bits for any trailing optional parameters beyond {@code
     * incomingCount} ({@code BIP065-D4}).
     */
    public static long remapOrdinalMask(
            long ifaceMask,
            boolean[] ifaceOptionals,
            boolean[] targetOptionals,
            int incomingCount) {
        long out = 0L;
        int ifaceBit = 0;
        int targetBit = 0;
        for (int i = 0; i < targetOptionals.length; i++) {
            boolean ifaceOpt =
                    ifaceOptionals != null && i < ifaceOptionals.length && ifaceOptionals[i];
            boolean omitted = false;
            if (i >= incomingCount) {
                omitted = true;
            } else if (ifaceOpt) {
                omitted = (ifaceMask & (1L << ifaceBit)) != 0L;
            }
            if (ifaceOpt) {
                ifaceBit++;
            }
            if (targetOptionals[i]) {
                if (omitted) {
                    out |= (1L << targetBit);
                }
                targetBit++;
            }
        }
        return out;
    }

    public static int remapOrdinalMaskInt(
            long ifaceMask,
            boolean[] ifaceOptionals,
            boolean[] targetOptionals,
            int incomingCount) {
        return (int) remapOrdinalMask(ifaceMask, ifaceOptionals, targetOptionals, incomingCount);
    }

    public static final class Binder {
        private final String[] parameters;
        private final int restIndex;
        private final int packedRestAt;
        private final Object[] args;
        private final String[] names;
        private final int[] matched;
        private final Iterable<?> restValue;
        private final BabbleException tooManyError;

        private Binder(
                String[] parameters,
                int keywordOnlyStart,
                int restIndex,
                boolean packRest,
                Object[] args,
                String[] names) {
            this.parameters = parameters;
            this.restIndex = restIndex;
            int kwStart = Math.min(keywordOnlyStart, parameters.length);
            this.args = args;
            this.names = names;
            if (names == null) {
                this.matched = null;
                this.tooManyError = null;
                if (restIndex >= 0) {
                    if (packRest) {
                        if (restIndex < args.length
                                && args[restIndex] instanceof ArgumentsView.PackedRest pr
                                && pr.iterable() instanceof Tuple t) {
                            this.packedRestAt = restIndex;
                            this.restValue = t;
                        } else {
                            this.packedRestAt = -1;
                            this.restValue = Tuple.fromSlice(args, restIndex);
                        }
                    } else {
                        int packed = -1;
                        for (int i = restIndex; i < args.length; i++) {
                            if (args[i] instanceof ArgumentsView.PackedRest) {
                                packed = i;
                                break;
                            }
                        }
                        this.packedRestAt = packed;
                        this.restValue =
                                packed >= 0
                                        ? Spreads.collectRest(args, restIndex, packed + 1)
                                        : Spreads.collectRest(args, restIndex);
                    }
                } else {
                    this.packedRestAt = -1;
                    this.restValue = null;
                }
                return;
            }
            this.packedRestAt = -1;
            int[] map = new int[parameters.length];
            java.util.Arrays.fill(map, -1);
            List<String> paramList = java.util.Arrays.asList(parameters);
            List<Object> restItems = restIndex >= 0 ? new java.util.ArrayList<>() : null;
            String firstOutOfPos = null;
            int extra = 0;
            int posCount = 0;
            for (int j = 0; j < args.length; j++) {
                String name = names[j];
                if (name == null) {
                    posCount++;
                    if (firstOutOfPos != null) {
                        throw new BabbleException(
                                "Named argument out of position: " + firstOutOfPos);
                    }
                    if (restIndex >= 0 && j >= restIndex) {
                        restItems.add(args[j]);
                    } else if (j < kwStart) {
                        map[j] = j;
                    } else {
                        extra++;
                    }
                    continue;
                }
                int pIdx = "_".equals(name) ? -1 : paramList.indexOf(name);
                if (pIdx < 0 || pIdx == restIndex) {
                    throw new BabbleException("No such parameter: " + name);
                }
                if (map[pIdx] >= 0) {
                    throw new BabbleException("Parameter given twice: " + name);
                }
                map[pIdx] = j;
                if (firstOutOfPos == null && (pIdx != j || pIdx >= kwStart)) {
                    firstOutOfPos = name;
                }
            }
            this.matched = map;
            this.restValue =
                    restItems != null
                            ? (packRest
                                    ? Tuple.ofTrusted(restItems.toArray())
                                    : Spreads.collectRest(restItems.toArray(), 0))
                            : null;
            this.tooManyError =
                    extra > 0 ? tooMany(Math.min(kwStart, parameters.length), posCount) : null;
        }

        /**
         * The argument for parameter {@code index}: by name, else by position, else {@link
         * Arguments#MISSING}.
         */
        public Object take(int index) {
            if (index == restIndex) {
                return restValue;
            }
            if (names == null) {
                if (restIndex >= 0 && index > restIndex) {
                    if (packedRestAt < 0) {
                        return MISSING;
                    }
                    int shifted = packedRestAt + (index - restIndex);
                    return shifted < args.length ? args[shifted] : MISSING;
                }
                return index < args.length ? args[index] : MISSING;
            }
            int found = matched[index];
            return found >= 0 ? args[found] : MISSING;
        }

        public BabbleException missing(int index) {
            return Arguments.missing(parameters[index]);
        }

        /** Like {@link #take}, throwing {@link #missing} when no argument matched. */
        public Object takeRequired(int index) {
            Object value = take(index);
            if (value == MISSING) {
                throw missing(index);
            }
            return value;
        }

        /** Arguments the caller supplied that no declared parameter claimed. */
        public void rejectLeftovers() {
            if (names == null) {
                if (restIndex < 0 && args.length > parameters.length) {
                    throw tooMany(parameters.length, args.length);
                }
                return;
            }
            if (tooManyError != null) {
                throw tooManyError;
            }
        }

        private static BabbleException tooMany(int declared, int given) {
            return new BabbleException(
                    "Too many parameters: " + declared + " declared, " + given + " given");
        }
    }
}
