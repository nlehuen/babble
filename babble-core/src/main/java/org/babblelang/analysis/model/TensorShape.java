package org.babblelang.analysis.model;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * AST-free dimensional shape, symbolic dimension expression, and algebraic constraint model for
 * {@link Type.Tensor} ({@code BIP033-D2}, {@code BIP033-D3}, {@code BIP033-D6}).
 */
public record TensorShape(List<ShapeItem> items) {

    /** 0-D scalar tensor shape ({@code tensor of float}). */
    public static final TensorShape SCALAR = new TensorShape(List.of());

    /** Default 1-D dynamic sequence shape ({@code array of T} / {@code slice of T}). */
    public static final TensorShape DYN_1D =
            new TensorShape(List.of(new ShapeItem.Axis(null, new DimExpr.Dyn())));

    /** Arbitrary-rank dynamic tensor shape ({@code tensor of (float, dyn...)}). */
    public static final TensorShape DYN_RANK = new TensorShape(List.of(new ShapeItem.Spread(null)));

    /** Singleton dynamic single-axis dimension ({@code dyn}). */
    public static final DimExpr.Dyn DYN_DIM = new DimExpr.Dyn();

    public TensorShape {
        items = items == null || items.isEmpty() ? List.of() : List.copyOf(items);
    }

    /** A single element of a tensor shape: either a positional/labeled axis or a shape spread. */
    public sealed interface ShapeItem {
        /** A single axis with an optional nominal label and a dimension expression. */
        record Axis(String label, DimExpr dim) implements ShapeItem {
            public Axis {
                Objects.requireNonNull(dim, "dim");
            }

            public Axis(DimExpr dim) {
                this(null, dim);
            }

            public Axis withLabel(String newLabel) {
                return Objects.equals(label, newLabel) ? this : new Axis(newLabel, dim);
            }

            public Axis unlabeled() {
                return label == null ? this : new Axis(null, dim);
            }

            public String format() {
                return label != null ? label + ": " + dim.format() : dim.format();
            }

            @Override
            public String toString() {
                return format();
            }
        }

        /**
         * A rank-polymorphic shape spread ({@code Batch...}) or dynamic spread ({@code dyn...}).
         */
        record Spread(TypeVar var) implements ShapeItem {
            public boolean isDynSpread() {
                return var == null;
            }

            public String format() {
                return (var == null ? "dyn" : var.name()) + "...";
            }

            @Override
            public String toString() {
                return format();
            }
        }
    }

    /**
     * An explicit algebraic equality constraint between two dimension expressions ({@code D == H *
     * K}).
     */
    public record DimConstraint(DimExpr left, DimExpr right) {
        public DimConstraint {
            Objects.requireNonNull(left, "left");
            Objects.requireNonNull(right, "right");
        }

        public DimConstraint substitute(Map<TypeVar, Type> env) {
            if (env == null || env.isEmpty()) {
                return this;
            }
            DimExpr nl = left.substitute(env);
            DimExpr nr = right.substitute(env);
            return (nl == left && nr == right) ? this : new DimConstraint(nl, nr);
        }

        public void collectVars(Set<TypeVar> out) {
            left.collectVars(out);
            right.collectVars(out);
        }

        public String format() {
            return left.format() + " == " + right.format();
        }

        @Override
        public String toString() {
            return format();
        }
    }

    /**
     * AST-free root of a path-dependent dimension expression ({@code BIP079-D1}, {@code
     * BIP079-D4}).
     */
    public sealed interface DimRoot {
        /** Immutable local {@code def} binding or constructor parameter. */
        record Local(SymbolId symbol, String name) implements DimRoot {
            public Local {
                Objects.requireNonNull(symbol, "symbol");
                Objects.requireNonNull(name, "name");
            }

            @Override
            public String format() {
                return name;
            }
        }

        /**
         * Positional parameter of a dependent function type ({@code BIP079-D4}): alpha-equivalent
         * by parameter index so {@code fn (a: M): T(a.D)} equals {@code fn (b: M): T(b.D)}.
         */
        record Param(int index, String name) implements DimRoot {
            public Param {
                if (index < 0) {
                    throw new IllegalArgumentException("Negative param index: " + index);
                }
                name = name != null ? name : ("$" + index);
            }

            @Override
            public boolean equals(Object o) {
                return this == o || (o instanceof Param p && index == p.index);
            }

            @Override
            public int hashCode() {
                return Integer.hashCode(index);
            }

            @Override
            public String format() {
                return name;
            }
        }

        /**
         * Enclosing {@code this} receiver of a {@code record}, {@code class}, or {@code interface}.
         */
        record This(String typeId) implements DimRoot {
            public This {
                Objects.requireNonNull(typeId, "typeId");
            }

            @Override
            public String format() {
                return "this";
            }
        }

        /** Top-level or module-exported immutable {@code def}. */
        record ModuleDef(String moduleKey, String name) implements DimRoot {
            public ModuleDef {
                Objects.requireNonNull(moduleKey, "moduleKey");
                Objects.requireNonNull(name, "name");
            }

            @Override
            public String format() {
                return name;
            }
        }

        String format();
    }

    /**
     * Symbolic, constant, dynamic, path-dependent, or algebraic dimension expression ({@code
     * BIP033-D3}, {@code BIP079}).
     */
    public sealed interface DimExpr {

        record Const(long value) implements DimExpr {
            @Override
            public String format() {
                return Long.toString(value);
            }

            @Override
            public String toString() {
                return format();
            }
        }

        record Var(TypeVar var) implements DimExpr {
            public Var {
                Objects.requireNonNull(var, "var");
            }

            @Override
            public String format() {
                return var.name();
            }

            @Override
            public String toString() {
                return format();
            }
        }

        /**
         * Path-dependent dimension expression rooted at a statically stable immutable {@code def},
         * parameter, {@code this}, or module {@code def} ({@code BIP079-D1}, {@code BIP079-D4}).
         */
        record Path(DimRoot root, List<String> fields) implements DimExpr {
            public Path {
                Objects.requireNonNull(root, "root");
                fields = fields == null || fields.isEmpty() ? List.of() : List.copyOf(fields);
            }

            public Path append(String field) {
                List<String> next = new ArrayList<>(fields.size() + 1);
                next.addAll(fields);
                next.add(field);
                return new Path(root, next);
            }

            public Path appendAll(List<String> extra) {
                if (extra == null || extra.isEmpty()) {
                    return this;
                }
                List<String> next = new ArrayList<>(fields.size() + extra.size());
                next.addAll(fields);
                next.addAll(extra);
                return new Path(root, next);
            }

            @Override
            public String format() {
                if (fields.isEmpty()) {
                    return root.format();
                }
                if (root instanceof DimRoot.This) {
                    return String.join(".", fields);
                }
                return root.format() + "." + String.join(".", fields);
            }

            @Override
            public String toString() {
                return format();
            }
        }

        record Dyn() implements DimExpr {
            @Override
            public String format() {
                return "dyn";
            }

            @Override
            public String toString() {
                return "dyn";
            }
        }

        record Add(DimExpr left, DimExpr right) implements DimExpr {
            public Add {
                Objects.requireNonNull(left, "left");
                Objects.requireNonNull(right, "right");
            }

            @Override
            public String format() {
                return left.format() + " + " + right.format();
            }

            @Override
            public String toString() {
                return format();
            }
        }

        record Sub(DimExpr left, DimExpr right) implements DimExpr {
            public Sub {
                Objects.requireNonNull(left, "left");
                Objects.requireNonNull(right, "right");
            }

            @Override
            public String format() {
                String rs =
                        (right instanceof Add || right instanceof Sub)
                                ? "(" + right.format() + ")"
                                : right.format();
                return left.format() + " - " + rs;
            }

            @Override
            public String toString() {
                return format();
            }
        }

        record Mul(DimExpr left, DimExpr right) implements DimExpr {
            public Mul {
                Objects.requireNonNull(left, "left");
                Objects.requireNonNull(right, "right");
            }

            @Override
            public String format() {
                return wrapMul(left) + " * " + wrapMul(right);
            }

            @Override
            public String toString() {
                return format();
            }
        }

        record Div(DimExpr left, DimExpr right) implements DimExpr {
            public Div {
                Objects.requireNonNull(left, "left");
                Objects.requireNonNull(right, "right");
            }

            @Override
            public String format() {
                String rs =
                        (right instanceof Add
                                        || right instanceof Sub
                                        || right instanceof Mul
                                        || right instanceof Div)
                                ? "(" + right.format() + ")"
                                : right.format();
                return wrapMul(left) + " / " + rs;
            }

            @Override
            public String toString() {
                return format();
            }
        }

        private static String wrapMul(DimExpr d) {
            return (d instanceof Add || d instanceof Sub) ? "(" + d.format() + ")" : d.format();
        }

        String format();

        default boolean hasDyn() {
            return switch (this) {
                case Dyn ignored -> true;
                case Const ignored -> false;
                case Var ignored -> false;
                case Path ignored -> false;
                case Add a -> a.left().hasDyn() || a.right().hasDyn();
                case Sub s -> s.left().hasDyn() || s.right().hasDyn();
                case Mul m -> m.left().hasDyn() || m.right().hasDyn();
                case Div d -> d.left().hasDyn() || d.right().hasDyn();
            };
        }

        default void collectVars(Set<TypeVar> out) {
            switch (this) {
                case Var v -> out.add(v.var());
                case Add a -> {
                    a.left().collectVars(out);
                    a.right().collectVars(out);
                }
                case Sub s -> {
                    s.left().collectVars(out);
                    s.right().collectVars(out);
                }
                case Mul m -> {
                    m.left().collectVars(out);
                    m.right().collectVars(out);
                }
                case Div d -> {
                    d.left().collectVars(out);
                    d.right().collectVars(out);
                }
                case Const ignored -> {}
                case Dyn ignored -> {}
                case Path ignored -> {}
            }
        }

        default void collectPaths(Set<Path> out) {
            switch (this) {
                case Path p -> out.add(p);
                case Add a -> {
                    a.left().collectPaths(out);
                    a.right().collectPaths(out);
                }
                case Sub s -> {
                    s.left().collectPaths(out);
                    s.right().collectPaths(out);
                }
                case Mul m -> {
                    m.left().collectPaths(out);
                    m.right().collectPaths(out);
                }
                case Div d -> {
                    d.left().collectPaths(out);
                    d.right().collectPaths(out);
                }
                case Const ignored -> {}
                case Var ignored -> {}
                case Dyn ignored -> {}
            }
        }

        default DimExpr mapLeaf(java.util.function.UnaryOperator<DimExpr> mapper) {
            return switch (this) {
                case Add a -> {
                    DimExpr nl = a.left().mapLeaf(mapper);
                    DimExpr nr = a.right().mapLeaf(mapper);
                    yield (nl == a.left() && nr == a.right()) ? a : new Add(nl, nr);
                }
                case Sub s -> {
                    DimExpr nl = s.left().mapLeaf(mapper);
                    DimExpr nr = s.right().mapLeaf(mapper);
                    yield (nl == s.left() && nr == s.right()) ? s : new Sub(nl, nr);
                }
                case Mul m -> {
                    DimExpr nl = m.left().mapLeaf(mapper);
                    DimExpr nr = m.right().mapLeaf(mapper);
                    yield (nl == m.left() && nr == m.right()) ? m : new Mul(nl, nr);
                }
                case Div d -> {
                    DimExpr nl = d.left().mapLeaf(mapper);
                    DimExpr nr = d.right().mapLeaf(mapper);
                    yield (nl == d.left() && nr == d.right()) ? d : new Div(nl, nr);
                }
                default -> {
                    DimExpr m = mapper.apply(this);
                    yield m != null ? m : this;
                }
            };
        }

        default DimExpr substitute(Map<TypeVar, Type> env) {
            if (env == null || env.isEmpty()) {
                return this;
            }
            return mapLeaf(leaf ->
                    leaf instanceof Var v && env.get(v.var()) instanceof Type.DimArg da
                            ? da.dim()
                            : leaf);
        }
    }

    public boolean isScalar() {
        return items.isEmpty();
    }

    /** True when this shape is the default 1-D dynamic shape {@code (dyn)} ({@code BIP108-D1}). */
    public boolean isDefault1D() {
        return items.size() == 1
                && items.getFirst() instanceof ShapeItem.Axis a
                && a.label() == null
                && a.dim() instanceof DimExpr.Dyn;
    }

    public int spreadIndex() {
        for (int i = 0; i < items.size(); i++) {
            if (items.get(i) instanceof ShapeItem.Spread) {
                return i;
            }
        }
        return -1;
    }

    public boolean hasSpread() {
        return spreadIndex() >= 0;
    }

    public boolean isDynRank() {
        return items.size() == 1 && items.get(0) instanceof ShapeItem.Spread s && s.isDynSpread();
    }

    public boolean isFixedRank() {
        return !hasSpread();
    }

    public int fixedRank() {
        return isFixedRank() ? items.size() : -1;
    }

    public boolean hasDyn() {
        for (ShapeItem item : items) {
            if (item instanceof ShapeItem.Spread s && s.isDynSpread()) {
                return true;
            }
            if (item instanceof ShapeItem.Axis a && a.dim().hasDyn()) {
                return true;
            }
        }
        return false;
    }

    public boolean isFullyLabeled() {
        if (items.isEmpty() || hasSpread()) {
            return false;
        }
        for (ShapeItem item : items) {
            if (!(item instanceof ShapeItem.Axis a) || a.label() == null) {
                return false;
            }
        }
        return true;
    }

    public boolean hasAnyLabel() {
        for (ShapeItem item : items) {
            if (item instanceof ShapeItem.Axis a && a.label() != null) {
                return true;
            }
        }
        return false;
    }

    public TensorShape stripLabels() {
        if (!hasAnyLabel()) {
            return this;
        }
        List<ShapeItem> out = new ArrayList<>(items.size());
        for (ShapeItem item : items) {
            out.add(item instanceof ShapeItem.Axis a ? a.unlabeled() : item);
        }
        return new TensorShape(out);
    }

    public void collectVars(Set<TypeVar> out) {
        for (ShapeItem item : items) {
            if (item instanceof ShapeItem.Axis a) {
                a.dim().collectVars(out);
            } else if (item instanceof ShapeItem.Spread s && s.var() != null) {
                out.add(s.var());
            }
        }
    }

    /**
     * Substitutes {@code dim} and {@code shape} bindings from {@code env}, preserving captured
     * nominal axis labels when a bare unlabeled {@code DimVar} or {@code ShapeVar} is instantiated
     * ({@code BIP033-D6}).
     */
    public TensorShape substitute(Map<TypeVar, Type> env) {
        if (env == null || env.isEmpty() || items.isEmpty()) {
            return this;
        }
        List<ShapeItem> out = new ArrayList<>(items.size());
        boolean changed = false;
        for (ShapeItem item : items) {
            if (item instanceof ShapeItem.Spread s && s.var() != null) {
                Type bound = env.get(s.var());
                if (bound instanceof Type.ShapeArg sa) {
                    out.addAll(sa.shape().items());
                    changed = true;
                } else {
                    out.add(s);
                }
            } else if (item instanceof ShapeItem.Axis a) {
                if (a.label() == null && a.dim() instanceof DimExpr.Var v) {
                    Type bound = env.get(v.var());
                    if (bound instanceof Type.DimArg da) {
                        out.add(new ShapeItem.Axis(da.label(), da.dim()));
                        changed = true;
                        continue;
                    }
                }
                DimExpr nd = a.dim().substitute(env);
                if (nd != a.dim()) {
                    out.add(new ShapeItem.Axis(a.label(), nd));
                    changed = true;
                } else {
                    out.add(a);
                }
            } else {
                out.add(item);
            }
        }
        return changed ? new TensorShape(out) : this;
    }

    public String format() {
        return items.stream().map(Object::toString).collect(Collectors.joining(", "));
    }

    public static String formatTensor(Type element, TensorShape shape) {
        if (shape == null || shape.isScalar()) {
            return "tensor of " + element;
        }
        return "tensor of (" + element + ", " + shape.format() + ")";
    }

    public static String formatArrayOrSlice(
            String keyword, Type element, Capability cap, TensorShape shape) {
        String prefix =
                cap == null || cap == Capability.CONST_SHARED ? "" : cap.surfacePrefixStored();
        if (shape == null || shape.isDefault1D()) {
            return keyword + " of " + prefix + TypeWalk.formatArrayElement(element);
        }
        return keyword + " of (" + prefix + element + ", " + shape.format() + ")";
    }

    public static boolean isValidTensorDType(Type t) {
        if (t == null || t == Type.ERROR || t == Type.NOTHING) {
            return false;
        }
        Type u = Type.unrefined(t);
        if (u instanceof TypeVar tv) {
            return tv.kind() == TypeVar.Kind.TYPE;
        }
        return u == Type.BYTE
                || u == Type.SHORT
                || u == Type.INT
                || u == Type.LONG
                || u == Type.FLOAT16
                || u == Type.BFLOAT16
                || u == Type.FLOAT
                || u == Type.DOUBLE
                || u == Type.BOOL;
    }

    /** Inversion of a single tensor axis expression for runtime {@code dim} reification. */
    public sealed interface AxisInversion permits AxisInversion.Linear, AxisInversion.Product {
        /** {@code actual == scale * var + offset} ({@code scale >= 1}). */
        record Linear(String varName, int scale, int offset) implements AxisInversion {
            public int solve(int actual) {
                return Math.floorDiv(actual - offset, scale);
            }
        }

        /** {@code actual == left * right} where both factors are {@code dim} variables. */
        record Product(String left, String right) implements AxisInversion {}
    }

    /**
     * Returns an algebraic inversion for a parameter-derivable axis expression, or {@code null}.
     */
    public static AxisInversion invertAxis(DimExpr d) {
        return switch (d) {
            case DimExpr.Var v -> new AxisInversion.Linear(v.var().name(), 1, 0);
            case DimExpr.Mul m
                    when m.left() instanceof DimExpr.Const c
                            && m.right() instanceof DimExpr.Var v
                            && c.value() > 0 ->
                    new AxisInversion.Linear(v.var().name(), (int) c.value(), 0);
            case DimExpr.Mul m
                    when m.right() instanceof DimExpr.Const c
                            && m.left() instanceof DimExpr.Var v
                            && c.value() > 0 ->
                    new AxisInversion.Linear(v.var().name(), (int) c.value(), 0);
            case DimExpr.Mul m
                    when m.left() instanceof DimExpr.Var vl
                            && m.right() instanceof DimExpr.Var vr ->
                    new AxisInversion.Product(vl.var().name(), vr.var().name());
            case DimExpr.Add a
                    when a.left() instanceof DimExpr.Var v
                            && a.right() instanceof DimExpr.Const c ->
                    new AxisInversion.Linear(v.var().name(), 1, (int) c.value());
            case DimExpr.Add a
                    when a.right() instanceof DimExpr.Var v
                            && a.left() instanceof DimExpr.Const c ->
                    new AxisInversion.Linear(v.var().name(), 1, (int) c.value());
            case DimExpr.Sub s
                    when s.left() instanceof DimExpr.Var v
                            && s.right() instanceof DimExpr.Const c ->
                    new AxisInversion.Linear(v.var().name(), 1, -(int) c.value());
            default -> null;
        };
    }

    /**
     * Solves parameter-derivable {@code dim} variables from parallel declared tensor shapes and
     * runtime axis extents ({@code BIP033} §9.3).
     */
    public static Map<String, Integer> deriveDimValues(
            List<TensorShape> paramShapes, List<int[]> actualShapes) {
        Map<String, Integer> known = new java.util.LinkedHashMap<>();
        List<int[]> products = new ArrayList<>();
        List<AxisInversion.Product> productSpecs = new ArrayList<>();
        int count = Math.min(paramShapes.size(), actualShapes.size());
        for (int i = 0; i < count; i++) {
            TensorShape shape = paramShapes.get(i);
            int[] actual = actualShapes.get(i);
            if (!shape.isFixedRank() || shape.fixedRank() != actual.length) {
                continue;
            }
            for (int a = 0; a < shape.fixedRank(); a++) {
                AxisInversion inv = invertAxis(((ShapeItem.Axis) shape.items().get(a)).dim());
                if (inv instanceof AxisInversion.Linear lin) {
                    known.putIfAbsent(lin.varName(), lin.solve(actual[a]));
                } else if (inv instanceof AxisInversion.Product prod) {
                    products.add(new int[] {actual[a]});
                    productSpecs.add(prod);
                }
            }
        }
        for (int i = 0; i < productSpecs.size(); i++) {
            AxisInversion.Product prod = productSpecs.get(i);
            int actual = products.get(i)[0];
            Integer lv = known.get(prod.left());
            Integer rv = known.get(prod.right());
            if (lv != null && lv > 0 && rv == null) {
                known.put(prod.right(), actual / lv);
            } else if (rv != null && rv > 0 && lv == null) {
                known.put(prod.left(), actual / rv);
            }
        }
        return known;
    }

    @Override
    public String toString() {
        return "(" + format() + ")";
    }
}
