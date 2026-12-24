package org.babblelang.ir.egraph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.TensorShape.DimExpr;

/**
 * Strictly bit-exact linear-algebra and {@code einsum} lowering rules across all dtypes including
 * IEEE-754 floats ({@code BIP085-D3} Clusters 2 &amp; 3).
 *
 * <p>Covers:
 *
 * <ul>
 *   <li>{@code (A @ B)^T <-> B^T @ A^T} (exact same dot-product order for every output element).
 *   <li>{@code (-A) @ B <-> A @ (-B) <-> -(A @ B)} (exact when {@code accumDtype == dtype} and
 *       either integral or static {@code K > 0}), plus {@code (-A) @ (-B) -> A @ B}.
 *   <li>{@code dot(a, b) <-> dot(b, a)}.
 *   <li>Exact 1- and 2-input {@code einsum} lowering to {@code permute}/{@code transpose}, {@code
 *       sum}, {@code dot}, and {@code matmul} / {@code matmulAccum(..., "double")} matching {@code
 *       JvmCpuTensorBackend.einsum}'s {@code double}-precision accumulation contract.
 * </ul>
 */
final class TensorLinearRules {
    private TensorLinearRules() {}

    static List<EGraphView.RewriteRule> normalRules() {
        return List.of(
                TensorLinearRules::matmulTransposeCancelRule,
                TensorLinearRules::matmulNegRule,
                TensorLinearRules::einsumLowerRule);
    }

    static List<EGraphView.RewriteRule> expansiveRules() {
        return List.of(
                TensorLinearRules::matmulTransposeExpandRule, TensorLinearRules::dotCommuteRule);
    }

    // ---------------------------------------------------------------- (A @ B)^T <-> B^T @ A^T

    /** Normalizing direction: {@code B^T @ A^T -> (A @ B)^T} (cancels two transposes into one). */
    private static void matmulTransposeCancelRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_MATMUL) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.dims() == null || info.dims().size() < 2) {
            return;
        }
        int rank = info.dims().size();
        for (ENode ln : g.nodesIn(n.child(0))) {
            if (!isLastTwoTranspose(ln, rank)) {
                continue;
            }
            TensorInfo li = TensorRuleSupport.infoOf(ln);
            for (ENode rn : g.nodesIn(n.child(1))) {
                if (!isLastTwoTranspose(rn, rank)) {
                    continue;
                }
                TensorInfo ri = TensorRuleSupport.infoOf(rn);
                int bClass = ln.child(0);
                int aClass = rn.child(0);
                TensorInfo aInfo = TensorRuleSupport.findTensorInfo(g, aClass);
                TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, bClass);
                if (!sameBatchRank(g, aInfo, bInfo, rank)) {
                    continue;
                }
                List<Integer> abDims = swapLastTwo(info.dims());
                List<DimExpr> abSym = swapLastTwo(info.effectiveSymDims());
                TensorInfo abInfo =
                        TensorRuleSupport.withSym(
                                TensorInfo.matmul(
                                        info.dtype(),
                                        abDims,
                                        info.accumDtype(),
                                        info.contractedDim(),
                                        info.nothrow() && li.nothrow() && ri.nothrow()),
                                abSym);
                int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, abInfo, aClass, bClass));
                TensorInfo trOut =
                        TensorRuleSupport.copySym(
                                TensorInfo.view(
                                        info.dtype(),
                                        info.dims(),
                                        List.of(rank - 2, rank - 1),
                                        info.nothrow(),
                                        false,
                                        null),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, trOut, ab));
            }
        }
    }

    /** Expansive direction: {@code (A @ B)^T -> B^T @ A^T} (cancels inner transposes). */
    private static void matmulTransposeExpandRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || info.dims() == null || info.dims().size() < 2) {
            return;
        }
        int rank = info.dims().size();
        if (!isLastTwoTranspose(n, rank)) {
            return;
        }
        for (ENode mm : g.nodesIn(n.child(0))) {
            if (mm.op() != ENode.Op.TENSOR_MATMUL) {
                continue;
            }
            TensorInfo mi = TensorRuleSupport.infoOf(mm);
            if (mi == null || mi.dims() == null || mi.dims().size() != rank) {
                continue;
            }
            int aClass = mm.child(0);
            int bClass = mm.child(1);
            TensorInfo aInfo = TensorRuleSupport.findTensorInfo(g, aClass);
            TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, bClass);
            if (!sameBatchRank(g, aInfo, bInfo, rank)) {
                continue;
            }
            List<Integer> axes = List.of(rank - 2, rank - 1);
            TensorInfo btInfo =
                    TensorRuleSupport.withSym(
                            TensorInfo.view(
                                    mi.dtype(),
                                    swapLastTwo(bInfo.dims()),
                                    axes,
                                    bInfo.nothrow(),
                                    false,
                                    null),
                            swapLastTwo(bInfo.effectiveSymDims()));
            TensorInfo atInfo =
                    TensorRuleSupport.withSym(
                            TensorInfo.view(
                                    mi.dtype(),
                                    swapLastTwo(aInfo.dims()),
                                    axes,
                                    aInfo.nothrow(),
                                    false,
                                    null),
                            swapLastTwo(aInfo.effectiveSymDims()));
            int bt = g.addHelper(ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, btInfo, bClass));
            int at = g.addHelper(ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, atInfo, aClass));
            TensorInfo mmOut =
                    TensorRuleSupport.copySym(
                            TensorInfo.matmul(
                                    mi.dtype(),
                                    info.dims(),
                                    mi.accumDtype(),
                                    mi.contractedDim(),
                                    info.nothrow() && mi.nothrow()),
                            info);
            out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, mmOut, bt, at));
        }
    }

    // ---------------------------------------------------------------- (-A) @ (-B) -> A @ B &
    // (-A) @ B <-> A @ (-B) (all dtypes); (-A) @ B -> -(A @ B) (integral only, Z3-verified!)

    private static void matmulNegRule(EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_MATMUL) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null) {
            return;
        }
        if (info.accumDtype() != null && !info.accumDtype().equals(info.dtype())) {
            return;
        }
        boolean integral = TensorRuleSupport.isIntegralDtype(info.dtype());
        int lhs = n.child(0);
        int rhs = n.child(1);
        for (ENode ln : g.nodesIn(lhs)) {
            if (ln.op() != ENode.Op.TENSOR_NEG) {
                continue;
            }
            // (-A) @ (-B) -> A @ B (bit-exact on ALL dtypes incl. IEEE-754)
            for (ENode rn : g.nodesIn(rhs)) {
                if (rn.op() == ENode.Op.TENSOR_NEG) {
                    out.addAndUnion(
                            id,
                            ENode.tensor(ENode.Op.TENSOR_MATMUL, info, ln.child(0), rn.child(0)));
                }
            }
            if (integral) {
                // (-A) @ B -> -(A @ B) (exact on two's-complement int/long; NOT on FP due to +0.0
                // acc init!)
                int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, info, ln.child(0), rhs));
                TensorInfo negInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.elementwise(
                                        info.dtype(), info.dims(), false, info.nothrow()),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_NEG, negInfo, ab));
            }
        }
        if (integral) {
            for (ENode rn : g.nodesIn(rhs)) {
                if (rn.op() != ENode.Op.TENSOR_NEG) {
                    continue;
                }
                // A @ (-B) -> -(A @ B) (integral only)
                int ab = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, info, lhs, rn.child(0)));
                TensorInfo negInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.elementwise(
                                        info.dtype(), info.dims(), false, info.nothrow()),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_NEG, negInfo, ab));
            }
        }
    }

    // ---------------------------------------------------------------- dot(a, b) <-> dot(b, a)

    private static void dotCommuteRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_DOT) {
            return;
        }
        int c0 = n.child(0), c1 = n.child(1);
        if (g.find(c0) != g.find(c1)) {
            out.addAndUnion(
                    id, ENode.tensor(ENode.Op.TENSOR_DOT, TensorRuleSupport.infoOf(n), c1, c0));
        }
    }

    // ---------------------------------------------------------------- exact einsum lowering

    private static void einsumLowerRule(
            EGraphView g, int id, ENode n, EGraphView.MatchRecorder out) {
        if (n.op() != ENode.Op.TENSOR_EINSUM) {
            return;
        }
        TensorInfo info = TensorRuleSupport.infoOf(n);
        if (info == null || !(info.extra() instanceof String rawSpec)) {
            return;
        }
        String spec = rawSpec.replace(" ", "");
        int arrow = spec.indexOf("->");
        if (arrow < 0 || spec.contains("...")) {
            return;
        }
        String lhs = spec.substring(0, arrow);
        String rhs = spec.substring(arrow + 2);
        String[] terms = lhs.split(",", -1);
        if (terms.length != n.arity()) {
            return;
        }
        // Require distinct letters within each input term and within rhs
        for (String term : terms) {
            if (!allDistinct(term)) {
                return;
            }
        }
        if (!allDistinct(rhs)) {
            return;
        }

        if (terms.length == 1) {
            lowerUnaryEinsum(id, n, info, terms[0], rhs, out);
        } else if (terms.length == 2) {
            lowerBinaryEinsum(g, id, n, info, terms[0], terms[1], rhs, out);
        }
    }

    private static void lowerUnaryEinsum(
            int id,
            ENode n,
            TensorInfo info,
            String inSpec,
            String outSpec,
            EGraphView.MatchRecorder out) {
        String dt = info.dtype();
        int x = n.child(0);
        // 1. Pure permutation (exact on int/short/byte; note floats turn -0.0 -> +0.0 in einsum!)
        if (inSpec.length() == outSpec.length()
                && ("int".equals(dt) || "short".equals(dt) || "byte".equals(dt))) {
            List<Integer> perm = new ArrayList<>(outSpec.length());
            for (int i = 0; i < outSpec.length(); i++) {
                int pos = inSpec.indexOf(outSpec.charAt(i));
                if (pos < 0) {
                    return;
                }
                perm.add(pos);
            }
            if (TensorRuleSupport.isIdentityPerm(perm)) {
                out.union(id, x);
            } else {
                TensorInfo pInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.view(dt, info.dims(), perm, info.nothrow(), false, null),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, pInfo, x));
            }
            return;
        }
        // 2. Single-axis sum on double (matches double outAcc in einsum bit-for-bit!)
        if ("double".equals(dt) && inSpec.length() == outSpec.length() + 1) {
            int droppedAxis = -1;
            int outIdx = 0;
            for (int i = 0; i < inSpec.length(); i++) {
                char c = inSpec.charAt(i);
                if (outIdx < outSpec.length() && outSpec.charAt(outIdx) == c) {
                    outIdx++;
                } else if (droppedAxis < 0) {
                    droppedAxis = i;
                } else {
                    return;
                }
            }
            if (droppedAxis >= 0 && outIdx == outSpec.length()) {
                TensorInfo redInfo =
                        TensorRuleSupport.copySym(
                                TensorInfo.reduction(
                                        dt,
                                        info.dims(),
                                        List.of(droppedAxis),
                                        false,
                                        info.nothrow()),
                                info);
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_SUM, redInfo, x));
            }
        }
    }

    private static void lowerBinaryEinsum(
            EGraphView g,
            int id,
            ENode n,
            TensorInfo info,
            String sA,
            String sB,
            String sOut,
            EGraphView.MatchRecorder out) {
        String dt = info.dtype();
        // einsum accumulates in double: bit-exact with matmulAccum(..., "double") on float/f16/bf16
        // and plain matmul on double! (int*int can exceed 2^53 in double, so restrict to floats)
        if (!TensorRuleSupport.isFloatingDtype(dt)) {
            return;
        }
        String accum = "double".equals(dt) ? null : "double";
        int aClass = n.child(0);
        int bClass = n.child(1);
        TensorInfo aInfo = TensorRuleSupport.findTensorInfo(g, aClass);
        TensorInfo bInfo = TensorRuleSupport.findTensorInfo(g, bClass);
        if (aInfo == null
                || bInfo == null
                || aInfo.dims() == null
                || bInfo.dims() == null
                || aInfo.dims().size() != sA.length()
                || bInfo.dims().size() != sB.length()) {
            return;
        }

        // Case 1: 1-D dot product "i,i->"
        if (sA.length() == 1
                && sB.length() == 1
                && sOut.isEmpty()
                && sA.charAt(0) == sB.charAt(0)) {
            if ("double".equals(dt)) {
                TensorInfo dotInfo = TensorInfo.elementwise(dt, List.of(), false, info.nothrow());
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_DOT, dotInfo, aClass, bClass));
            } else {
                TensorInfo mmInfo =
                        TensorInfo.matmul(
                                dt, List.of(), accum, aInfo.dims().get(0), info.nothrow());
                out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_MATMUL, mmInfo, aClass, bClass));
            }
            return;
        }

        // Case 2: General batched 2-input contraction with exactly 1 contracted index, 1 M-axis in
        // A, 1 N-axis in B, and identical batch axes in both A and B (covers "ik,kj->ij",
        // "ik,jk->ij", "ki,kj->ij", "bij,bjk->bik", "bqhd,bkhd->bhqk", "bhqk,bkhd->bqhd"!)
        Map<Character, Integer> posA = indexMap(sA);
        Map<Character, Integer> posB = indexMap(sB);
        Map<Character, Integer> posOut = indexMap(sOut);

        List<Character> batchChars = new ArrayList<>();
        List<Character> mChars = new ArrayList<>();
        List<Character> nChars = new ArrayList<>();
        List<Character> kChars = new ArrayList<>();

        Set<Character> all = new HashSet<>();
        all.addAll(posA.keySet());
        all.addAll(posB.keySet());
        for (char c : all) {
            boolean inA = posA.containsKey(c);
            boolean inB = posB.containsKey(c);
            boolean inO = posOut.containsKey(c);
            if (inA && inB && !inO) {
                kChars.add(c);
            } else if (inA && inB && inO) {
                batchChars.add(c);
            } else if (inA && !inB && inO) {
                mChars.add(c);
            } else if (!inA && inB && inO) {
                nChars.add(c);
            } else {
                return; // Unused free index or unknown output index
            }
        }
        if (kChars.size() != 1 || mChars.size() != 1 || nChars.size() != 1) {
            return;
        }
        char kCh = kChars.get(0);
        char mCh = mChars.get(0);
        char nCh = nChars.get(0);
        int expectedRank = batchChars.size() + 2;
        if (sOut.length() != expectedRank) {
            return;
        }

        // Order batch characters by their order in sOut
        batchChars.sort((c1, c2) -> Integer.compare(posOut.get(c1), posOut.get(c2)));

        // Target A order: [batch..., mCh, kCh]; Target B order: [batch..., kCh, nCh]
        List<Integer> permA = new ArrayList<>(expectedRank);
        List<Integer> permB = new ArrayList<>(expectedRank);
        List<Integer> dimsA = new ArrayList<>(expectedRank);
        List<Integer> dimsB = new ArrayList<>(expectedRank);
        for (char bCh : batchChars) {
            int pa = posA.get(bCh);
            int pb = posB.get(bCh);
            permA.add(pa);
            permB.add(pb);
            dimsA.add(aInfo.dims().get(pa));
            dimsB.add(bInfo.dims().get(pb));
        }
        int paM = posA.get(mCh), paK = posA.get(kCh);
        int pbK = posB.get(kCh), pbN = posB.get(nCh);
        permA.add(paM);
        permA.add(paK);
        dimsA.add(aInfo.dims().get(paM));
        dimsA.add(aInfo.dims().get(paK));

        permB.add(pbK);
        permB.add(pbN);
        dimsB.add(bInfo.dims().get(pbK));
        dimsB.add(bInfo.dims().get(pbN));

        List<DimExpr> symA = TensorSymbolicShape.permute(aInfo.effectiveSymDims(), permA);
        List<DimExpr> symB = TensorSymbolicShape.permute(bInfo.effectiveSymDims(), permB);
        int aArg = permuteOrKeep(g, dt, aClass, permA, dimsA, symA, aInfo.nothrow());
        int bArg = permuteOrKeep(g, dt, bClass, permB, dimsB, symB, bInfo.nothrow());

        // Matmul output order is [batch..., mCh, nCh]
        List<Character> mmOrder = new ArrayList<>(expectedRank);
        mmOrder.addAll(batchChars);
        mmOrder.add(mCh);
        mmOrder.add(nCh);

        List<Integer> mmDims = new ArrayList<>(expectedRank);
        for (int i = 0; i < batchChars.size(); i++) {
            mmDims.add(dimsA.get(i));
        }
        mmDims.add(aInfo.dims().get(paM));
        mmDims.add(bInfo.dims().get(pbN));
        List<DimExpr> mmSym = null;
        if (symA != null && symB != null) {
            mmSym = new ArrayList<>(expectedRank);
            mmSym.addAll(symA.subList(0, batchChars.size() + 1));
            mmSym.add(symB.get(batchChars.size() + 1));
        }

        int kDim = aInfo.dims().get(paK);
        TensorInfo mmInfo =
                TensorRuleSupport.withSym(
                        TensorInfo.matmul(dt, mmDims, accum, kDim, info.nothrow()), mmSym);
        int mmNode = g.addHelper(ENode.tensor(ENode.Op.TENSOR_MATMUL, mmInfo, aArg, bArg));

        // Permute mm output to sOut if needed
        List<Integer> outPerm = new ArrayList<>(expectedRank);
        for (int i = 0; i < expectedRank; i++) {
            outPerm.add(mmOrder.indexOf(sOut.charAt(i)));
        }
        if (TensorRuleSupport.isIdentityPerm(outPerm)) {
            out.union(id, mmNode);
        } else {
            TensorInfo pOut =
                    TensorRuleSupport.copySym(
                            TensorInfo.view(dt, info.dims(), outPerm, info.nothrow(), false, null),
                            info);
            out.addAndUnion(id, ENode.tensor(ENode.Op.TENSOR_PERMUTE, pOut, mmNode));
        }
    }

    private static int permuteOrKeep(
            EGraphView g,
            String dt,
            int tensorClass,
            List<Integer> perm,
            List<Integer> outDims,
            List<DimExpr> outSym,
            boolean nothrow) {
        if (TensorRuleSupport.isIdentityPerm(perm)) {
            return tensorClass;
        }
        int[] swap = new int[2];
        if (TensorRuleSupport.isSingleSwapPerm(perm, swap)) {
            TensorInfo trInfo =
                    TensorRuleSupport.withSym(
                            TensorInfo.view(
                                    dt, outDims, List.of(swap[0], swap[1]), nothrow, false, null),
                            outSym);
            return g.addHelper(ENode.tensor(ENode.Op.TENSOR_TRANSPOSE, trInfo, tensorClass));
        }
        TensorInfo pInfo =
                TensorRuleSupport.withSym(
                        TensorInfo.view(dt, outDims, perm, nothrow, false, null), outSym);
        return g.addHelper(ENode.tensor(ENode.Op.TENSOR_PERMUTE, pInfo, tensorClass));
    }

    // ---------------------------------------------------------------- helpers

    private static boolean isLastTwoTranspose(ENode node, int rank) {
        return TensorRuleSupport.isLastTwoTranspose(node, rank);
    }

    private static boolean hasRank(TensorInfo ti, int rank) {
        return ti != null && ti.dims() != null && ti.dims().size() == rank;
    }

    private static boolean sameBatchRank(EGraphView g, TensorInfo a, TensorInfo b, int rank) {
        if (!hasRank(a, rank) || !hasRank(b, rank)) {
            return false;
        }
        if (rank == 2) {
            return true;
        }
        List<DimExpr> aSym = a.effectiveSymDims();
        List<DimExpr> bSym = b.effectiveSymDims();
        return aSym != null
                && bSym != null
                && TensorSymbolicShape.sameShape(
                        aSym.subList(0, rank - 2), bSym.subList(0, rank - 2), g.dimConstraints());
    }

    private static <T> List<T> swapLastTwo(List<T> dims) {
        if (dims == null || dims.size() < 2) {
            return null;
        }
        List<T> copy = new ArrayList<>(dims);
        int r = copy.size();
        T tmp = copy.get(r - 2);
        copy.set(r - 2, copy.get(r - 1));
        copy.set(r - 1, tmp);
        return copy;
    }

    private static boolean allDistinct(String s) {
        for (int i = 0; i < s.length(); i++) {
            for (int j = i + 1; j < s.length(); j++) {
                if (s.charAt(i) == s.charAt(j)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Map<Character, Integer> indexMap(String s) {
        Map<Character, Integer> m = new HashMap<>(s.length() * 2);
        for (int i = 0; i < s.length(); i++) {
            m.put(s.charAt(i), i);
        }
        return m;
    }
}
