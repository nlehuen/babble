package org.babblelang.analysis;

import java.util.List;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.ast.AstText;
import org.babblelang.common.CallSite;

/**
 * Source-text and {@link CallSite} formatting helpers shared by the analysis passes and the {@code
 * Interpreter} ({@code BIP027-I1}, {@code BIP015-D4}).
 */
public final class SyntaxText {
    private SyntaxText() {}

    /**
     * Call site for an operator method call, matching the messages of the equivalent explicit call
     * ({@code a + b}, {@code a.plus(b)}; {@code -a}, {@code a.neg()}).
     */
    public static CallSite operatorSite(
            AstNode node, String receiver, String method, String argument, String sourceName) {
        String[] argTexts = argument == null ? new String[0] : new String[] {argument};
        return new CallSite(sourceName, node.line(), receiver + "." + method, argTexts);
    }

    /**
     * The source text of an assignment's target: {@code x}, or {@code obj.x}, which is the left
     * operand of the operator a compound assignment applies.
     */
    public static String targetText(AstExpr.Assign ctx) {
        if (ScopeAnalysis.assignIndexTarget(ctx) != null) {
            return AstText.compact(ctx.lhs());
        }
        String name = ScopeAnalysis.assignName(ctx);
        AstExpr receiver = ScopeAnalysis.assignReceiver(ctx);
        return receiver == null ? name : AstText.compact(receiver) + "." + name;
    }

    /** The static description of a call, as both backends build it. */
    public static CallSite callSite(AstExpr.Call ctx, String sourceName) {
        List<AstExpr.CallArg> args = ctx.args();
        String[] argTexts = new String[args.size()];
        for (int i = 0; i < argTexts.length; i++) {
            argTexts[i] = AstText.compact(args.get(i).value());
        }
        return new CallSite(sourceName, ctx.line(), AstText.compact(ctx.callee()), argTexts);
    }

    /** The names of a call's arguments, parallel to them, or null when none is named. */
    public static String[] callNames(AstExpr.Call ctx) {
        List<AstExpr.CallArg> args = ctx.args();
        String[] names = null;
        for (int i = 0; i < args.size(); i++) {
            String name = args.get(i).label();
            if (name != null) {
                if (names == null) {
                    names = new String[args.size()];
                }
                names[i] = name;
            }
        }
        return names;
    }
}
