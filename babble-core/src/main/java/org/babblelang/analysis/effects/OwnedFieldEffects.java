package org.babblelang.analysis.effects;

import org.babblelang.analysis.effects.AliasHeapModel.Ownership;
import org.babblelang.analysis.effects.AliasHeapModel.ValueRef;
import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.analysis.typed.ResolvedTarget;
import org.babblelang.analysis.typed.TypedExpr;

/**
 * Effects and ownership of owned fields, {@code private} instance fields declared {@code unique}
 * ({@code BIP109}).
 *
 * <p>Soundness of {@code var} fields does not rest on alias analysis of the object: a value enters
 * only when it is deeply unique and unnamed, no expression ever borrows it from the field, and
 * {@code move(this.f)} clears the field at run time as it hands the value out. So at most one
 * reference to it exists, even when the object is aliased or its method is re-entered.
 */
final class OwnedFieldEffects {
    private OwnedFieldEffects() {}

    static boolean isTake(TypedExpr.InvokeValue iv) {
        return iv.resolvedTarget() instanceof ResolvedTarget.Call.BuiltinOwnership bo
                && ResolvedTarget.Call.BuiltinOwnership.TAKE.equals(bo.name());
    }

    /** {@code move(this.f)}: a write of {@code this} that yields a value nothing else refers to. */
    static EvalResult evalTake(CoreEffectAnalyzer w, TypedExpr.InvokeValue iv) {
        TypedExpr.FieldRead read = (TypedExpr.FieldRead) iv.args().get(0).expr();
        String field = read.fieldName();
        w.accum.stmtHasSideEffect = true;
        EvalResult recv = w.eval(read.receiver());
        Capability fieldCap =
                MemberReadEffectAnalyzer.resolveMemberFieldCapability(
                        w, w.effectiveType(read.receiver()), field);
        w.eval(iv.calleeExpr());
        w.recordCap(read, EvalResult.of(ValueRef.EMPTY, Capability.adapt(recv.cap(), fieldCap)));
        MatchEffectAnalyzer.checkCaseFieldAssign(w, field, iv);
        if (w.flow.constructingSelf) {
            w.reportOnce("Cannot move field ." + field + " inside init", iv);
            return EvalResult.of(ValueRef.EMPTY, fieldCap);
        }
        w.accum.recordThisFieldRead(field);
        w.accum.recordThisFieldMutated(field);
        EffectEscapeRules.recordTargetRead(
                w.state, recv.ref(), w.effectiveType(read.receiver()), recv.cap(), true, w);
        w.recordTargetMutation(
                recv.ref(), read.receiver(), "move of field ." + field, iv, true, false, true);
        w.markStoredIntoField(
                recv.ref(),
                ValueRef.EMPTY,
                Capability.CONST_SHARED,
                Type.NULL,
                field,
                w.isEncapsulatedPrivateField(field),
                iv);
        if (w.ec.javaResolver.isDeeplyImmutable(iv.type())) {
            return EvalResult.EMPTY_CONST_SHARED;
        }
        return EvalResult.of(w.flow.allocate(iv.nodeId(), Ownership.UNIQUE, null), fieldCap);
    }

    /** Reports a read of an owned {@code var} field, whose value may only be moved out. */
    static boolean reportRead(CoreEffectAnalyzer w, TypedExpr sel, String field) {
        if (!(sel instanceof TypedExpr.FieldRead read) || !isMutableField(read, field)) {
            return false;
        }
        w.reportOnce(
                "Cannot read unique var field ."
                        + field
                        + ": take its value with move(this."
                        + field
                        + ") and assign it back",
                sel);
        return true;
    }

    static void reportCompoundAssign(CoreEffectAnalyzer w, TypedExpr assign, String field) {
        w.reportOnce(
                "Cannot read unique var field ."
                        + field
                        + ": take its value with move(this."
                        + field
                        + ") and assign it back",
                assign);
    }

    private static boolean isMutableField(TypedExpr.FieldRead read, String field) {
        for (Type t : Type.membersOf(Type.withoutNull(read.receiver().type()))) {
            if (t instanceof InstanceType inst) {
                TypeDescriptor.Member member = inst.descriptor().findMember(field);
                if (member != null && member.isMutable()) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Checks that a value stored in an owned field is unnamed and deeply unique. */
    static void checkStore(
            CoreEffectAnalyzer w,
            ValueRef value,
            Capability valueCap,
            Capability fieldCap,
            Type valueType,
            String field,
            TypedExpr at) {
        if (w.ec.javaResolver.isDeeplyImmutable(valueType)) {
            return;
        }
        if (checkUnnamed(w, value, valueCap, field, at)) {
            w.checkTransfer(value, valueCap, fieldCap, valueType, valueType, "field ." + field, at);
        }
    }

    /** Requires {@code move(x)} to store a named unique value, so that no name keeps it. */
    static boolean checkUnnamed(
            CoreEffectAnalyzer w, ValueRef value, Capability valueCap, String field, TypedExpr at) {
        if (value != null && value.sourceBinding() != null && valueCap.isUnique()) {
            String name = w.bindingDisplayName(value.sourceBinding());
            w.reportOnce(
                    "Cannot store "
                            + name
                            + " in unique field ."
                            + field
                            + ": use move("
                            + name
                            + ")",
                    at);
            return false;
        }
        return true;
    }
}
