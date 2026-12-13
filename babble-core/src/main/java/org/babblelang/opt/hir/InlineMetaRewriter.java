package org.babblelang.opt.hir;

import org.babblelang.common.SourceSpan;
import org.babblelang.ir.hir.ExprMeta;
import org.babblelang.ir.hir.HirClass;
import org.babblelang.ir.hir.HirExpr;
import org.babblelang.ir.hir.HirFunction;
import org.babblelang.ir.hir.HirInterface;
import org.babblelang.ir.hir.HirModule;
import org.babblelang.ir.hir.InlineSite;
import org.babblelang.opt.HirRewriter;

/**
 * Stamps cloned callee expressions with {@link InlineSite} provenance chains during {@link
 * InlinePass} ({@code BIP062-D7}).
 */
final class InlineMetaRewriter {
    private InlineMetaRewriter() {}

    /** Resolves the logical callee module name for {@code calleeFn}. */
    static String calleeModuleOf(HirFunction calleeFn, HirModule currentModule) {
        if (calleeFn.sourceModule() != null && !calleeFn.sourceModule().isEmpty()) {
            return calleeFn.sourceModule();
        }
        return currentModule != null ? currentModule.sourceName() : null;
    }

    /** Resolves the human-readable Babble callee symbol name for {@code calleeFn}. */
    static String calleeSymbolOf(HirFunction calleeFn, HirModule currentModule) {
        boolean isDetachedCrossModule =
                calleeFn.sourceModule() != null
                        && !calleeFn.sourceModule().isEmpty()
                        && (currentModule == null
                                || !calleeFn.sourceModule().equals(currentModule.sourceName()));
        if (isDetachedCrossModule && calleeFn.name() != null && !calleeFn.name().isEmpty()) {
            return calleeFn.name();
        }
        if (calleeFn.ownerClassId() >= 0 && currentModule != null) {
            HirClass owner = currentModule.clazz(calleeFn.ownerClassId());
            if (owner != null && calleeFn.memberName() != null) {
                return owner.displayName() + "." + calleeFn.memberName();
            }
        }
        if (calleeFn.ownerInterfaceId() >= 0 && currentModule != null) {
            HirInterface ownerIface = currentModule.iface(calleeFn.ownerInterfaceId());
            if (ownerIface != null && calleeFn.memberName() != null) {
                return ownerIface.displayName() + "." + calleeFn.memberName();
            }
        }
        if (calleeFn.lambdaOwnerJvmName() != null
                && calleeFn.name() != null
                && !calleeFn.name().isEmpty()
                && (calleeFn.jvmMethodName() == null
                        || !calleeFn.jvmMethodName().startsWith("lambda$"))) {
            return HirClass.displayNameFromJvm(calleeFn.lambdaOwnerJvmName(), null)
                    + "."
                    + calleeFn.name();
        }
        if (calleeFn.name() != null && !calleeFn.name().isEmpty()) {
            return calleeFn.name();
        }
        if (calleeFn.memberName() != null && !calleeFn.memberName().isEmpty()) {
            return calleeFn.memberName();
        }
        String jvm = calleeFn.jvmMethodName();
        if (jvm != null) {
            if (jvm.startsWith("lambda$")
                    && !jvm.startsWith("lambda$fn$")
                    && !jvm.startsWith("lambda$default$")) {
                String rest = jvm.substring("lambda$".length());
                if (rest.endsWith("$unboxed")) {
                    rest = rest.substring(0, rest.length() - "$unboxed".length());
                }
                int lastDollar = rest.lastIndexOf('$');
                if (lastDollar > 0) {
                    return rest.substring(0, lastDollar) + ".<fn>";
                }
            }
            int fnMarker = jvm.indexOf("$fn$");
            if (fnMarker > 0) {
                return jvm.substring(0, fnMarker) + ".<fn>";
            }
        }
        String mod = calleeModuleOf(calleeFn, currentModule);
        if (mod != null && !mod.isEmpty() && calleeFn.line() > 0) {
            return "<fn at " + mod + ":" + calleeFn.line() + ">";
        }
        return "<fn>";
    }

    /**
     * Stamps {@code expr} and all its descendants with an {@link InlineSite} chain rooted at {@code
     * callSiteSpan} / {@code callerInlineSite}.
     */
    static HirExpr stamp(
            HirExpr expr,
            String calleeModule,
            String calleeSymbol,
            SourceSpan callSiteSpan,
            InlineSite callerInlineSite) {
        if (expr == null) {
            return null;
        }
        HirExpr rewritten =
                HirRewriter.rewriteChildren(
                        expr,
                        child ->
                                stamp(
                                        child,
                                        calleeModule,
                                        calleeSymbol,
                                        callSiteSpan,
                                        callerInlineSite));
        ExprMeta meta = rewritten.meta();
        SourceSpan nodeSpan = meta.span();
        if (nodeSpan.sourceName() == null && calleeModule != null) {
            nodeSpan = nodeSpan.withSourceName(calleeModule);
        }
        InlineSite nextSite;
        if (meta.inlineSite() != null) {
            // Nested inline: preserve inner callee chain and link its tail to this call site.
            nextSite =
                    appendParent(
                            meta.inlineSite(),
                            calleeModule,
                            calleeSymbol,
                            callSiteSpan,
                            callerInlineSite);
        } else {
            nextSite =
                    new InlineSite(
                            calleeModule, calleeSymbol, nodeSpan, callSiteSpan, callerInlineSite);
        }
        return HirRewriter.withMeta(rewritten, meta.withSpanAndInlineSite(nodeSpan, nextSite));
    }

    private static InlineSite appendParent(
            InlineSite inner,
            String outerCalleeModule,
            String outerCalleeSymbol,
            SourceSpan outerCallSiteSpan,
            InlineSite outerCallerSite) {
        if (inner.parent() == null) {
            SourceSpan middleSpan = inner.callSiteSpan();
            if (middleSpan.sourceName() == null && outerCalleeModule != null) {
                middleSpan = middleSpan.withSourceName(outerCalleeModule);
            }
            InlineSite middle =
                    new InlineSite(
                            outerCalleeModule,
                            outerCalleeSymbol,
                            middleSpan,
                            outerCallSiteSpan,
                            outerCallerSite);
            return new InlineSite(
                    inner.calleeModule(),
                    inner.calleeSymbol(),
                    inner.calleeSpan(),
                    middleSpan,
                    middle);
        }
        return new InlineSite(
                inner.calleeModule(),
                inner.calleeSymbol(),
                inner.calleeSpan(),
                inner.callSiteSpan(),
                appendParent(
                        inner.parent(),
                        outerCalleeModule,
                        outerCalleeSymbol,
                        outerCallSiteSpan,
                        outerCallerSite));
    }
}
