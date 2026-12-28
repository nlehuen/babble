package org.babblelang.analysis;

import org.babblelang.analysis.model.Capability;
import org.babblelang.analysis.model.InstanceType;
import org.babblelang.analysis.model.QualType;
import org.babblelang.analysis.model.Type;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;

/**
 * Typing rules of owned fields, {@code private} instance fields declared {@code unique} ({@code
 * BIP109}). A {@code def} field lends its value and never gives it away. A {@code var} field is
 * only ever emptied by {@code move(this.f)}, which leaves {@code null} behind, or filled by {@code
 * this.f = v}, so its value has a single reference whatever aliases the object has.
 */
final class UniqueFields {
    private UniqueFields() {}

    /** A {@code var} owned field must be nullable, for {@code move(this.f)} to empty it. */
    static void checkDeclaration(
            TypeChecker checker, AstNode decl, String name, boolean isVar, QualType declared) {
        if (isVar
                && declared.capability().isUnique()
                && declared.type() != Type.ERROR
                && !Type.containsNull(declared.type())) {
            checker.warn(
                    "Unique var field must be nullable: "
                            + name
                            + " (move(this."
                            + name
                            + ") leaves null in it)",
                    decl);
        }
    }

    /** Whether {@code ctx} assigns an owned field. */
    static boolean isAssignedField(TypeChecker checker, AstExpr.Assign ctx) {
        if (!(ScopeAnalysis.assignReceiver(ctx) instanceof AstExpr.This self)) {
            return false;
        }
        Type receiver = checker.synth(self, TypeChecker.Role.SELECTOR_RECEIVER);
        TypeDescriptor.Member member =
                MemberTypes.assignedBabbleMember(receiver, ScopeAnalysis.assignName(ctx), true);
        TypeNode.Member astMember = checker.pass.memberNode(member);
        if (astMember == null) {
            return isOwned(member);
        }
        AstNode decl = astMember.declaration;
        Capability.Position pos =
                ScopeAnalysis.fieldPosition(decl, !(receiver instanceof InstanceType));
        if (pos != Capability.Position.PRIVATE_FIELD) {
            return false;
        }
        var annotation =
                decl instanceof AstExpr.Def def
                        ? def.typeAnnotation()
                        : ScopeAnalysis.paramType(decl);
        return annotation != null
                && checker.annotator
                        .qualAnnotation(annotation, checker.scopeOf(decl), pos)
                        .capability()
                        .isUnique();
    }

    static boolean isOwned(TypeDescriptor.Member member) {
        return member != null && member.capability != null && member.capability.isUnique();
    }

    /** Whether {@code member} is emptied by {@code move(this.f)} and can't be read otherwise. */
    static boolean isTakeable(TypeDescriptor.Member member) {
        return isOwned(member) && member.isMutable();
    }
}
