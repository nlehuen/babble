package org.babblelang.engine.impl;

import java.util.List;
import java.util.Objects;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.model.LoweringTargets;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.BabbleFlagSet;
import org.babblelang.runtime.jvm.Types;

/**
 * Interpreter execution helpers for contextual {@code flagset} and {@code flagset of E} ({@code
 * BIP082}).
 */
final class InterpreterFlagSetOps {
    private InterpreterFlagSetOps() {}

    /** Resolves unshadowed bare {@code flagset} in {@link Interpreter#visitSelector}. */
    static Object resolveBareSelector(
            Interpreter interp, BabbleParser.SelectorContext ctx, String name) {
        if (!"flagset".equals(name) || interp.namespace().isDeclared(name)) {
            return null;
        }
        return BabbleFlagSet.BARE_FACTORY;
    }

    /** Handles {@code flagset of E} type application in {@link Interpreter#visitTypeApply}. */
    static Object applyType(Interpreter interp, BabbleParser.TypeApplyContext ctx, Object target) {
        if (target != BabbleFlagSet.BARE_FACTORY) {
            return target;
        }
        LoweringTargets.FlagSetTarget fsTarget = interp.scopes.lowering().flagSetTarget(ctx);
        for (ParserRuleContext p = ctx.getParent(); fsTarget == null; p = p.getParent()) {
            fsTarget = interp.scopes.lowering().flagSetTarget(p);
        }
        return new BabbleFlagSet.Factory(schemaFor(interp, fsTarget));
    }

    /** Executes a bare {@code flagset(...)} call (empty via expected type, or from enum args). */
    static Object executeBareFactoryCall(
            Interpreter interp, BabbleParser.CallContext ctx, Object[] args) {
        Object result =
                args.length == 0
                        ? BabbleFlagSet.empty(
                                schemaFor(interp, interp.scopes.lowering().flagSetTarget(ctx)))
                        : BabbleFlagSet.BARE_FACTORY.ofArgs(args);
        return Types.check(result, interp.scopes.lowering().checkedType(ctx));
    }

    static BabbleFlagSet.Schema schemaFor(
            Interpreter interp, LoweringTargets.FlagSetTarget target) {
        String id = target.enumTypeId();
        List<?> canonical =
                Objects.requireNonNullElse(interp.runtime.modules().interpretedEnum(id), List.of());
        return BabbleFlagSet.Schema.forInterpreted(
                id, target.enumName(), target.wide(), target.sparse(), canonical);
    }
}
