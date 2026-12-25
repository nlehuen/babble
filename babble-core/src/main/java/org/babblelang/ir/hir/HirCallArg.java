package org.babblelang.ir.hir;

import java.util.AbstractList;
import java.util.ArrayList;
import java.util.List;

/**
 * Call argument (positional when {@link #name()} is {@code null}, named otherwise; {@link
 * #spread()} is {@code true} for a {@code ...tuple} spread argument, {@code BIP059}).
 */
public record HirCallArg(String name, HirExpr value, boolean spread) {
    public HirCallArg(String name, HirExpr value) {
        this(name, value, false);
    }

    public static HirCallArg positional(HirExpr value) {
        return new HirCallArg(null, value, false);
    }

    public static List<HirCallArg> positionalList(List<HirExpr> exprs) {
        if (exprs == null || exprs.isEmpty()) {
            return List.of();
        }
        List<HirCallArg> out = new ArrayList<>(exprs.size());
        for (HirExpr e : exprs) {
            out.add(new HirCallArg(null, e, false));
        }
        return List.copyOf(out);
    }

    public static List<HirExpr> argValues(List<HirCallArg> args) {
        if (args.isEmpty()) {
            return List.of();
        }
        return new AbstractList<>() {
            @Override
            public HirExpr get(int index) {
                return args.get(index).value();
            }

            @Override
            public int size() {
                return args.size();
            }
        };
    }

    public HirCallArg withValue(HirExpr newValue) {
        return newValue == value ? this : new HirCallArg(name, newValue, spread);
    }
}
