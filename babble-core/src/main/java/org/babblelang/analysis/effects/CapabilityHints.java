package org.babblelang.analysis.effects;

import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.FunctionType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.typed.BindingId;
import org.babblelang.analysis.typed.StructuredFlow;
import org.babblelang.analysis.typed.TypedCallable;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedTreeWalk;

/**
 * Actionable {@code help:} lines for capability errors whose fix is a missing keyword somewhere
 * else ({@code BIP100-D3}). Only runs once an error is being reported.
 *
 * <p>AST-free.
 */
final class CapabilityHints {
    private CapabilityHints() {}

    /** The help line for {@code message} reported at {@code site}, or {@code null}. */
    static String helpFor(CoreEffectAnalyzer w, String message, TypedExpr site) {
        if (message.startsWith("Cannot call mut method")
                || message.startsWith("Cannot assign to field")) {
            return closureMutatesThis(w, site)
                    ? "write 'fn mut' on this closure to let it change 'this'"
                    : null;
        }
        if (message.startsWith("Cannot call const shared method")
                && message.endsWith("on mut shared value")) {
            return "a method that only reads needs no 'shared': a plain 'fn' method accepts any"
                    + " receiver";
        }
        if (message.startsWith("Cannot pass const borrowed value to const shared")
                || message.startsWith("Cannot pass const borrowed value to non-borrow Java")
                || message.startsWith("Cannot transfer const borrowed to const shared")) {
            String callee = borrowedCallee(w, site);
            return callee != null
                    ? "'"
                            + callee
                            + "' returns a const borrowed value, which cannot be stored; if it"
                            + " returns a new or shared value, write ': shared ...' as its return"
                            + " type"
                    : null;
        }
        return null;
    }

    /**
     * Whether {@code site} changes {@code this} from a plain closure inside a {@code mut} method.
     */
    private static boolean closureMutatesThis(CoreEffectAnalyzer w, TypedExpr site) {
        TypedCallable closure = w.ownerCallable;
        if (closure == null || !isClosure(closure) || w.thisCap.isMut()) {
            return false;
        }
        TypedExpr receiver =
                switch (site) {
                    case TypedExpr.CallMethod call -> call.receiver();
                    case TypedExpr.BoundMethod bound -> bound.receiver();
                    case TypedExpr.FieldWrite write -> write.receiver();
                    case null, default -> site;
                };
        if (!(receiver instanceof TypedExpr.ThisRef)) {
            return false;
        }
        TypedCallable outer = w.tree.callable(closure.enclosingCallableId());
        while (outer != null && isClosure(outer)) {
            outer = w.tree.callable(outer.enclosingCallableId());
        }
        return outer != null
                && (outer.isConstructor() || outer.declaredEffects().receiverCapability().isMut());
    }

    private static boolean isClosure(TypedCallable callable) {
        return callable.kind() == TypedCallable.CallableKind.FUNCTION
                && callable.memberName() == null
                && callable.enclosingCallableId() > 0;
    }

    /**
     * The name of the Babble function whose declared return type made {@code site} {@code const
     * borrowed}: {@code site} is the call itself, or a local initialized with it.
     */
    private static String borrowedCallee(CoreEffectAnalyzer w, TypedExpr site) {
        TypedExpr value = StructuredFlow.unwrapTransparent(site);
        if (value instanceof TypedExpr.VarRef ref && ref.binding() != null) {
            value = initializerOf(w.ownerCallable, ref.binding());
        }
        return switch (value) {
            case TypedExpr.CallBabble call when returnsBorrowed(call.calleeExpr().type()) ->
                    w.tree.textOf(call.calleeSpan());
            case TypedExpr.CallMethod call when returnsBorrowed(call.calleeType()) ->
                    call.methodName();
            case null, default -> null;
        };
    }

    private static boolean returnsBorrowed(Type callee) {
        return callee instanceof FunctionType fn
                && fn.returnCapability() == Capability.CONST_BORROWED;
    }

    private static TypedExpr initializerOf(TypedCallable owner, BindingId binding) {
        return owner == null ? null : findInitializer(owner.body(), binding);
    }

    private static TypedExpr findInitializer(TypedExpr expr, BindingId binding) {
        if (expr instanceof TypedExpr.LocalDecl decl && binding.equals(decl.binding())) {
            return decl.isVar() ? null : StructuredFlow.unwrapTransparent(decl.init());
        }
        TypedExpr[] found = new TypedExpr[1];
        if (expr != null) {
            TypedTreeWalk.forEachChild(
                    expr,
                    child -> {
                        if (found[0] == null) {
                            found[0] = findInitializer(child, binding);
                        }
                    });
        }
        return found[0];
    }
}
