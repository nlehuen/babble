package org.babblelang.analysis.types;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorShape;
import org.babblelang.analysis.model.TensorShape.DimConstraint;
import org.babblelang.analysis.model.TensorShape.DimExpr;
import org.babblelang.analysis.model.TensorShape.ShapeItem;
import org.babblelang.analysis.model.Type;

/**
 * Compile-time checker and output-shape synthesizer for {@code tensor.einsum(spec, ...)} and
 * named-axis {@code tensor.contract(a, b, "axis", ...)} ({@code BIP033-D9}, {@code E0243}).
 */
public final class EinsumChecker {
    private EinsumChecker() {}

    public record CheckResult(
            boolean ok, TensorShape outShape, String canonicalSpec, String error) {
        public static CheckResult fail(String msg) {
            return new CheckResult(false, null, null, msg);
        }
    }

    public static CheckResult checkEinsum(
            String spec, List<Type.Tensor> inputs, List<DimConstraint> constraints) {
        if (spec == null || spec.isBlank()) {
            return CheckResult.fail("Einsum specification must be a non-empty constant string");
        }
        String cleaned = spec.replace(" ", "");
        String[] arrow = cleaned.split("->", -1);
        if (arrow.length > 2) {
            return CheckResult.fail("Malformed einsum specification (multiple '->'): " + spec);
        }
        String[] lhsParts = arrow[0].split(",", -1);
        if (lhsParts.length != inputs.size()) {
            return CheckResult.fail(
                    "Einsum expects "
                            + lhsParts.length
                            + " tensor operand(s) for '"
                            + spec
                            + "', got "
                            + inputs.size());
        }

        // Track dimension and optional axis label for each subscript letter
        Map<Character, DimExpr> letterDims = new LinkedHashMap<>();
        Map<Character, String> letterLabels = new LinkedHashMap<>();
        Map<Character, Integer> letterCounts = new LinkedHashMap<>();
        List<ShapeItem> ellipsisItems = null;
        boolean hasEllipsis = false;

        for (int idx = 0; idx < lhsParts.length; idx++) {
            String term = lhsParts[idx];
            TensorShape shape = inputs.get(idx).shape();
            int ellPos = term.indexOf("...");
            if (ellPos >= 0 && term.indexOf("...", ellPos + 3) >= 0) {
                return CheckResult.fail("Einsum term has multiple ellipses: " + term);
            }
            String prefix = ellPos >= 0 ? term.substring(0, ellPos) : term;
            String suffix = ellPos >= 0 ? term.substring(ellPos + 3) : "";
            for (int c = 0; c < prefix.length(); c++) {
                if (!Character.isLetter(prefix.charAt(c))) {
                    return CheckResult.fail(
                            "Invalid einsum subscript character '" + prefix.charAt(c) + "'");
                }
            }
            for (int c = 0; c < suffix.length(); c++) {
                if (!Character.isLetter(suffix.charAt(c))) {
                    return CheckResult.fail(
                            "Invalid einsum subscript character '" + suffix.charAt(c) + "'");
                }
            }

            if (shape.isDynRank()) {
                for (int c = 0; c < prefix.length(); c++) {
                    char ch = prefix.charAt(c);
                    letterCounts.merge(ch, 1, Integer::sum);
                    letterDims.putIfAbsent(ch, TensorShape.DYN_DIM);
                }
                for (int c = 0; c < suffix.length(); c++) {
                    char ch = suffix.charAt(c);
                    letterCounts.merge(ch, 1, Integer::sum);
                    letterDims.putIfAbsent(ch, TensorShape.DYN_DIM);
                }
                if (ellPos >= 0) {
                    hasEllipsis = true;
                }
                continue;
            }

            if (ellPos < 0) {
                if (!shape.isFixedRank()) {
                    return CheckResult.fail(
                            "Einsum term '"
                                    + term
                                    + "' without '...' cannot match rank-polymorphic shape "
                                    + shape);
                }
                if (shape.fixedRank() != term.length()) {
                    return CheckResult.fail(
                            "Einsum operand "
                                    + idx
                                    + " rank mismatch: '"
                                    + term
                                    + "' expects rank "
                                    + term.length()
                                    + ", got "
                                    + shape);
                }
                for (int a = 0; a < term.length(); a++) {
                    char ch = term.charAt(a);
                    ShapeItem.Axis axis = (ShapeItem.Axis) shape.items().get(a);
                    String err =
                            bindLetter(
                                    ch, axis, letterDims, letterLabels, letterCounts, constraints);
                    if (err != null) {
                        return CheckResult.fail(err);
                    }
                }
            } else {
                hasEllipsis = true;
                int fixedNeeded = prefix.length() + suffix.length();
                if (shape.isFixedRank()) {
                    int rank = shape.fixedRank();
                    if (rank < fixedNeeded) {
                        return CheckResult.fail(
                                "Einsum operand "
                                        + idx
                                        + " rank too small for '"
                                        + term
                                        + "': got "
                                        + shape);
                    }
                    int ellLen = rank - fixedNeeded;
                    for (int a = 0; a < prefix.length(); a++) {
                        String err =
                                bindLetter(
                                        prefix.charAt(a),
                                        (ShapeItem.Axis) shape.items().get(a),
                                        letterDims,
                                        letterLabels,
                                        letterCounts,
                                        constraints);
                        if (err != null) return CheckResult.fail(err);
                    }
                    List<ShapeItem> curEll =
                            shape.items().subList(prefix.length(), prefix.length() + ellLen);
                    if (ellipsisItems == null) {
                        ellipsisItems = new ArrayList<>(curEll);
                    } else if (!ellipsisMatches(ellipsisItems, curEll, constraints)) {
                        return CheckResult.fail("Einsum ellipsis batch shape mismatch");
                    }
                    for (int a = 0; a < suffix.length(); a++) {
                        String err =
                                bindLetter(
                                        suffix.charAt(a),
                                        (ShapeItem.Axis)
                                                shape.items().get(prefix.length() + ellLen + a),
                                        letterDims,
                                        letterLabels,
                                        letterCounts,
                                        constraints);
                        if (err != null) return CheckResult.fail(err);
                    }
                } else {
                    // Spread shape: match suffix from end if available
                    List<ShapeItem> items = shape.items();
                    int totalItems = items.size();
                    if (totalItems < suffix.length() + prefix.length()) {
                        return CheckResult.fail(
                                "Einsum operand " + idx + " shape too short: " + shape);
                    }
                    for (int a = 0; a < prefix.length(); a++) {
                        if (items.get(a) instanceof ShapeItem.Axis ax) {
                            String err =
                                    bindLetter(
                                            prefix.charAt(a),
                                            ax,
                                            letterDims,
                                            letterLabels,
                                            letterCounts,
                                            constraints);
                            if (err != null) return CheckResult.fail(err);
                        }
                    }
                    for (int a = 0; a < suffix.length(); a++) {
                        if (items.get(totalItems - suffix.length() + a)
                                instanceof ShapeItem.Axis ax) {
                            String err =
                                    bindLetter(
                                            suffix.charAt(a),
                                            ax,
                                            letterDims,
                                            letterLabels,
                                            letterCounts,
                                            constraints);
                            if (err != null) return CheckResult.fail(err);
                        }
                    }
                    if (ellipsisItems == null) {
                        ellipsisItems =
                                new ArrayList<>(
                                        items.subList(
                                                prefix.length(), totalItems - suffix.length()));
                    }
                }
            }
        }

        // Build output subscript
        String rhs;
        if (arrow.length == 2) {
            rhs = arrow[1];
        } else {
            StringBuilder sb = new StringBuilder();
            if (hasEllipsis) sb.append("...");
            letterCounts.entrySet().stream()
                    .filter(e -> e.getValue() == 1)
                    .map(Map.Entry::getKey)
                    .sorted()
                    .forEach(sb::append);
            rhs = sb.toString();
        }

        Set<Character> seenOut = new LinkedHashSet<>();
        List<ShapeItem> outItems = new ArrayList<>();
        int rEll = rhs.indexOf("...");
        if (rEll >= 0 && rhs.indexOf("...", rEll + 3) >= 0) {
            return CheckResult.fail("Einsum output has multiple ellipses: " + rhs);
        }
        for (int i = 0; i < rhs.length(); ) {
            if (i == rEll) {
                if (ellipsisItems != null) {
                    outItems.addAll(ellipsisItems);
                } else {
                    outItems.add(new ShapeItem.Spread(null));
                }
                i += 3;
                continue;
            }
            char ch = rhs.charAt(i++);
            if (!Character.isLetter(ch)) {
                return CheckResult.fail("Invalid einsum output subscript '" + ch + "'");
            }
            if (!seenOut.add(ch)) {
                return CheckResult.fail("Duplicate einsum output subscript '" + ch + "'");
            }
            DimExpr d = letterDims.get(ch);
            if (d == null) {
                return CheckResult.fail(
                        "Einsum output subscript '" + ch + "' not present in inputs");
            }
            String lbl = letterLabels.get(ch);
            outItems.add(new ShapeItem.Axis(lbl, d));
        }

        String canonical = arrow[0] + "->" + rhs;
        if (inputs.stream().allMatch(t -> t.shape().isFixedRank())) {
            // One unused character for each axis, so that later stages need no shapes
            StringBuilder axes = new StringBuilder();
            for (int i = 0; ellipsisItems != null && i < ellipsisItems.size(); i++) {
                axes.append((char) ('\u0100' + i));
            }
            canonical = canonical.replace("...", axes);
        }
        return new CheckResult(true, new TensorShape(outItems), canonical, null);
    }

    public static CheckResult checkContract(
            Type.Tensor a,
            Type.Tensor b,
            List<String> contractLabels,
            List<DimConstraint> constraints) {
        if (!a.shape().isFixedRank() || !b.shape().isFixedRank()) {
            return CheckResult.fail("tensor.contract requires fixed-rank labeled tensors");
        }
        if (contractLabels.isEmpty()) {
            return CheckResult.fail("tensor.contract requires at least one axis label");
        }
        Map<String, ShapeItem.Axis> aMap = new LinkedHashMap<>();
        for (ShapeItem item : a.shape().items()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) item;
            if (ax.label() == null) {
                return CheckResult.fail(
                        "tensor.contract requires labeled axes on left operand: " + a.shape());
            }
            aMap.put(ax.label(), ax);
        }
        Map<String, ShapeItem.Axis> bMap = new LinkedHashMap<>();
        for (ShapeItem item : b.shape().items()) {
            ShapeItem.Axis ax = (ShapeItem.Axis) item;
            if (ax.label() == null) {
                return CheckResult.fail(
                        "tensor.contract requires labeled axes on right operand: " + b.shape());
            }
            bMap.put(ax.label(), ax);
        }
        Set<String> contracted = new LinkedHashSet<>(contractLabels);
        for (String lbl : contracted) {
            if (!aMap.containsKey(lbl)) {
                return CheckResult.fail(
                        "Unknown axis label '" + lbl + "' on left operand " + a.shape());
            }
            if (!bMap.containsKey(lbl)) {
                return CheckResult.fail(
                        "Unknown axis label '" + lbl + "' on right operand " + b.shape());
            }
        }
        // Assign unique letters to each distinct axis label across a and b
        Map<String, Character> labelToLetter = new LinkedHashMap<>();
        char nextLetter = 'a';
        StringBuilder lhsA = new StringBuilder();
        for (ShapeItem item : a.shape().items()) {
            String lbl = ((ShapeItem.Axis) item).label();
            Character ch = labelToLetter.get(lbl);
            if (ch == null) {
                ch = nextLetter++;
                labelToLetter.put(lbl, ch);
            }
            lhsA.append(ch);
        }
        StringBuilder lhsB = new StringBuilder();
        for (ShapeItem item : b.shape().items()) {
            String lbl = ((ShapeItem.Axis) item).label();
            Character ch = labelToLetter.get(lbl);
            if (ch == null) {
                ch = nextLetter++;
                labelToLetter.put(lbl, ch);
            }
            lhsB.append(ch);
        }
        StringBuilder rhs = new StringBuilder();
        for (Map.Entry<String, Character> e : labelToLetter.entrySet()) {
            if (!contracted.contains(e.getKey())) {
                rhs.append(e.getValue());
            }
        }
        String spec = lhsA + "," + lhsB + "->" + rhs;
        return checkEinsum(spec, List.of(a, b), constraints);
    }

    private static String bindLetter(
            char ch,
            ShapeItem.Axis axis,
            Map<Character, DimExpr> dims,
            Map<Character, String> labels,
            Map<Character, Integer> counts,
            List<DimConstraint> constraints) {
        counts.merge(ch, 1, Integer::sum);
        DimExpr existing = dims.get(ch);
        if (existing == null) {
            dims.put(ch, axis.dim());
            if (axis.label() != null) {
                labels.put(ch, axis.label());
            }
            return null;
        }
        String existingLbl = labels.get(ch);
        if (existingLbl != null && axis.label() != null && !existingLbl.equals(axis.label())) {
            return "Einsum subscript '"
                    + ch
                    + "' axis label mismatch: '"
                    + existingLbl
                    + "' vs '"
                    + axis.label()
                    + "'";
        }
        if (existingLbl == null && axis.label() != null) {
            labels.put(ch, axis.label());
        }
        if (existing instanceof DimExpr.Dyn) {
            dims.put(ch, axis.dim());
            return null;
        }
        if (axis.dim() instanceof DimExpr.Dyn) {
            return null;
        }
        if (!DimAlgebra.areEquivalent(existing, axis.dim(), constraints)) {
            return "Einsum subscript '"
                    + ch
                    + "' dimension mismatch: "
                    + existing
                    + " vs "
                    + axis.dim();
        }
        return null;
    }

    private static boolean ellipsisMatches(
            List<ShapeItem> a, List<ShapeItem> b, List<DimConstraint> constraints) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) instanceof ShapeItem.Axis aa && b.get(i) instanceof ShapeItem.Axis ba) {
                if (!(aa.dim() instanceof DimExpr.Dyn)
                        && !(ba.dim() instanceof DimExpr.Dyn)
                        && !DimAlgebra.areEquivalent(aa.dim(), ba.dim(), constraints)) {
                    return false;
                }
            }
        }
        return true;
    }
}
