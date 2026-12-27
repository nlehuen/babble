package org.babblelang.analysis.typed;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.babblelang.analysis.model.CallableParam;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.analysis.model.PrimitiveKind;
import org.babblelang.analysis.model.TupleType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;

/**
 * AST-free call argument binder implementing {@code BIP021-D23} (positional + keyword binding),
 * variadic rest parameters ({@code BIP021-D5}), and keyword-only parameters ({@code BIP053-I1}).
 */
public final class ArgumentBinder {
    private ArgumentBinder() {}

    public record BindResult(
            int[] paramToArg,
            List<String> unknownNames,
            String outOfPosition,
            String duplicate,
            int extraPositional,
            int positionalCount,
            int distinctNameCount,
            int keywordOnlyStart,
            int restParam,
            int[] restArgs) {
        public boolean hasErrors(List<CallableParam> parameters) {
            if (!unknownNames.isEmpty()
                    || outOfPosition != null
                    || duplicate != null
                    || extraPositional > 0) {
                return true;
            }
            for (int i = 0; i < parameters.size(); i++) {
                if (i == restParam) {
                    continue;
                }
                if (paramToArg[i] < 0 && !parameters.get(i).optional()) {
                    return true;
                }
            }
            return false;
        }

        public LoweringTargets.ArgumentBinding toArgumentBinding(
                int argCount,
                boolean[] argIsSpread,
                PrimitiveKind restElementKind,
                LoweringTargets.SpreadAdapt[] argAdapts) {
            return toArgumentBinding(argCount, argIsSpread, restElementKind, argAdapts, false);
        }

        public LoweringTargets.ArgumentBinding toArgumentBinding(
                int argCount,
                boolean[] argIsSpread,
                PrimitiveKind restElementKind,
                LoweringTargets.SpreadAdapt[] argAdapts,
                boolean isPackRest) {
            boolean reordered = restParam >= 0;
            int missingParamBits = 0;
            boolean seenOmitted = false;
            for (int p = 0; p < paramToArg.length; p++) {
                if (p == restParam) {
                    continue;
                }
                int a = paramToArg[p];
                if (a < 0) {
                    seenOmitted = true;
                    if (p < 32) {
                        missingParamBits |= (1 << p);
                    }
                } else {
                    if (a != p || seenOmitted) {
                        reordered = true;
                    }
                }
            }
            boolean[] restSpreads = null;
            if (restParam >= 0) {
                restSpreads = new boolean[restArgs.length];
                for (int i = 0; i < restArgs.length; i++) {
                    restSpreads[i] = argIsSpread[restArgs[i]];
                }
            }
            return new LoweringTargets.ArgumentBinding(
                    paramToArg,
                    argCount,
                    reordered,
                    missingParamBits,
                    restParam,
                    restArgs,
                    restSpreads,
                    restElementKind != null ? restElementKind : PrimitiveKind.NONE,
                    argAdapts,
                    isPackRest);
        }
    }

    public static int keywordOnlyStart(List<CallableParam> parameters) {
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).keywordOnly()) {
                return i;
            }
        }
        return parameters.size();
    }

    public static int restParamIndex(List<CallableParam> parameters) {
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).rest() || parameters.get(i).packRest()) {
                return i;
            }
        }
        return -1;
    }

    public static BindResult bind(List<CallableParam> parameters, String[] names) {
        int n = parameters.size();
        int kwStart = keywordOnlyStart(parameters);
        int restIdx = restParamIndex(parameters);
        int[] map = new int[n];
        Arrays.fill(map, -1);
        List<String> unknown = new ArrayList<>();
        Set<String> distinct = new LinkedHashSet<>();
        List<Integer> restArgList = restIdx >= 0 ? new ArrayList<>() : null;
        String firstOutOfPos = null;
        String outOfPosError = null;
        String dupError = null;
        int extra = 0;
        int posCount = 0;
        for (int j = 0; j < names.length; j++) {
            String name = names[j];
            if (name == null) {
                posCount++;
                if (firstOutOfPos != null) {
                    if (outOfPosError == null) {
                        outOfPosError = firstOutOfPos;
                    }
                } else if (restIdx >= 0 && j >= restIdx) {
                    restArgList.add(j);
                } else if (j < kwStart) {
                    map[j] = j;
                } else {
                    extra++;
                }
            } else {
                boolean added = distinct.add(name);
                int pIdx = -1;
                if (!"_".equals(name)) {
                    for (int i = 0; i < n; i++) {
                        if (name.equals(parameters.get(i).name())) {
                            pIdx = i;
                            break;
                        }
                    }
                }
                if (pIdx < 0 || pIdx == restIdx) {
                    if (added) {
                        unknown.add(name);
                    }
                } else {
                    if (map[pIdx] >= 0) {
                        if (dupError == null) {
                            dupError = name;
                        }
                    } else {
                        map[pIdx] = j;
                    }
                    if ((pIdx != j || pIdx >= kwStart) && firstOutOfPos == null) {
                        firstOutOfPos = name;
                    }
                }
            }
        }
        int[] restArgs =
                restArgList == null
                        ? null
                        : restArgList.stream().mapToInt(Integer::intValue).toArray();
        return new BindResult(
                map,
                unknown,
                outOfPosError,
                dupError,
                extra,
                posCount,
                distinct.size(),
                kwStart,
                restIdx,
                restArgs);
    }

    public static LoweringTargets.ArgumentBinding computeArgumentBinding(
            List<CallableParam> parameters,
            List<TypedExpr.CallArg> arguments,
            PrimitiveKind restElementKind,
            LoweringTargets.SpreadAdapt[] argAdapts) {
        String[] names = new String[arguments.size()];
        boolean[] spreads = new boolean[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            TypedExpr.CallArg arg = arguments.get(i);
            names[i] = arg.namedParam();
            spreads[i] = arg.isSpread();
        }
        BindResult res = bind(parameters, names);
        if (res.hasErrors(parameters)) {
            return null;
        }
        boolean isPackRest = res.restParam() >= 0 && parameters.get(res.restParam()).packRest();
        // Tuple spreads feeding fixed positional parameters (including prefix params before a
        // rest/packRest param) must be expanded dynamically at call time unless already adapted as
        // a BIP021 sequence argument.
        for (int i = 0; i < arguments.size(); i++) {
            boolean adapted = argAdapts != null && i < argAdapts.length && argAdapts[i] != null;
            if (spreads[i]
                    && !adapted
                    && (res.restParam() < 0 || i < res.restParam())
                    && arguments.get(i).expr().type() instanceof TupleType) {
                return null;
            }
        }
        PrimitiveKind rk = restElementKind;
        if (rk == null && res.restParam() >= 0 && !isPackRest) {
            rk = PrimitiveKind.of(parameters.get(res.restParam()).type());
        }
        return res.toArgumentBinding(arguments.size(), spreads, rk, argAdapts, isPackRest);
    }

    /** Returns the formal parameter index that {@code arguments.get(argPos)} binds to, or -1. */
    public static int parameterIndexForArg(
            List<CallableParam> parameters, List<TypedExpr.CallArg> arguments, int argPos) {
        if (parameters == null || arguments == null || argPos < 0 || argPos >= arguments.size()) {
            return -1;
        }
        String argName = arguments.get(argPos).namedParam();
        if (argName != null) {
            for (int i = 0; i < parameters.size(); i++) {
                if (argName.equals(parameters.get(i).name())) {
                    return i;
                }
            }
            return -1;
        }
        String[] names = new String[arguments.size()];
        for (int i = 0; i < arguments.size(); i++) {
            names[i] = arguments.get(i).namedParam();
        }
        BindResult res = bind(parameters, names);
        int[] matched = res.paramToArg();
        for (int pIdx = 0; pIdx < matched.length; pIdx++) {
            if (matched[pIdx] == argPos) {
                return pIdx;
            }
        }
        if (res.restParam() >= 0 && res.restArgs() != null) {
            for (int restArg : res.restArgs()) {
                if (restArg == argPos) {
                    return res.restParam();
                }
            }
        }
        return -1;
    }

    @FunctionalInterface
    public interface ConstructorParamLookup {
        List<CallableParam> lookup(TypeDescriptor descriptor, int ctorIndex);
    }

    /**
     * Computes the static {@link LoweringTargets.ArgumentBinding} for a function, constructor,
     * delegating {@code this(...)}, or function-union callee ({@code BIP098-D6}).
     */
    public static LoweringTargets.ArgumentBinding deriveCalleeBinding(
            Type callee,
            List<TypedExpr.CallArg> arguments,
            PrimitiveKind restKind,
            LoweringTargets.SpreadAdapt[] spreadAdapts,
            boolean isDelegatingThis,
            TypeDescriptor delegatingOwner,
            int ctorIndex,
            ConstructorParamLookup ctorLookup) {
        if (callee instanceof FunctionType fn) {
            return computeArgumentBinding(fn.parameters(), arguments, restKind, spreadAdapts);
        }
        if (isDelegatingThis && delegatingOwner != null && ctorLookup != null) {
            List<CallableParam> params = ctorLookup.lookup(delegatingOwner, ctorIndex);
            return params != null
                    ? computeArgumentBinding(params, arguments, restKind, spreadAdapts)
                    : null;
        }
        if (callee instanceof Type.ClassValue cv
                && !cv.descriptor().isInterface()
                && ctorLookup != null) {
            int cIdx = Math.max(0, ctorIndex);
            List<CallableParam> params = ctorLookup.lookup(cv.descriptor(), cIdx);
            return params != null
                    ? computeArgumentBinding(params, arguments, restKind, spreadAdapts)
                    : null;
        }
        if (callee instanceof Type.Union union) {
            LoweringTargets.ArgumentBinding agreed = null;
            for (Type member : union.members()) {
                LoweringTargets.ArgumentBinding b =
                        deriveCalleeBinding(
                                member,
                                arguments,
                                restKind,
                                spreadAdapts,
                                isDelegatingThis,
                                delegatingOwner,
                                ctorIndex,
                                ctorLookup);
                if (b == null) {
                    return null;
                }
                if (agreed == null) {
                    agreed = b;
                } else if (!Arrays.equals(agreed.paramToArg(), b.paramToArg())
                        || agreed.restParam() != b.restParam()) {
                    return null;
                }
            }
            return agreed;
        }
        return null;
    }

    /** Resolves the static {@link LoweringTargets.ArrayCreationKind} for an {@code array} call. */
    public static LoweringTargets.ArrayCreationKind resolveArrayCreationKind(
            boolean isArrayOfFactory, List<TypedExpr.CallArg> arguments) {
        if (!isArrayOfFactory) {
            if (arguments.size() == 1) {
                String name0 = arguments.get(0).namedParam();
                if ("from".equals(name0)) {
                    return LoweringTargets.ArrayCreationKind.FROM;
                }
                if (name0 == null) {
                    return LoweringTargets.ArrayCreationKind.SIZE;
                }
                return null;
            }
            if (arguments.size() == 2 && arguments.get(0).namedParam() == null) {
                String name1 = arguments.get(1).namedParam();
                if ("init".equals(name1)) {
                    return LoweringTargets.ArrayCreationKind.SIZE_INIT;
                }
                if (name1 == null) {
                    return LoweringTargets.ArrayCreationKind.SIZE_FN;
                }
            }
            return null;
        }
        for (TypedExpr.CallArg arg : arguments) {
            if (arg.namedParam() != null) {
                return null;
            }
        }
        return LoweringTargets.ArrayCreationKind.OF;
    }
}
