package org.babblelang.analysis;

import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.babblelang.analysis.model.TypeDescriptor;
import org.babblelang.ast.AstExpr;
import org.babblelang.ast.AstNode;
import org.babblelang.common.SourceSpan;

/**
 * Front-end same-module closure validation for {@code sealed interface} declarations ({@code
 * BIP099-D1}, {@code BIP099-D2}).
 */
final class SealedInterfaceChecks {
    private SealedInterfaceChecks() {}

    /**
     * Validates all {@code sealed interface} closure invariants across the current module and
     * populates each sealed interface's {@link TypeDescriptor#permittedSubtypes}.
     */
    static void validateAndPopulate(BlockScopes pass, ScopeAnalysis analysis) {
        Set<String> exports = new LinkedHashSet<>(java.util.Arrays.asList(analysis.exports()));
        Map<TypeDescriptor, Boolean> exportedTypes = new IdentityHashMap<>();
        for (String exp : exports) {
            AstNode defNode = pass.fileScope.names.get(exp);
            if (defNode instanceof AstExpr.Def def && def.value() != null) {
                TypeNode tn = pass.typeNodes.get(def.value());
                if (tn != null) {
                    exportedTypes.put(tn.descriptor, Boolean.TRUE);
                }
            }
        }
        String src = analysis.sourceName();
        for (TypeNode sub : pass.types) {
            TypeDescriptor subDesc = sub.descriptor;
            boolean isAnonOrLocal = !subDesc.fileScope || isAnonymousType(pass, sub);
            for (Object parent : subDesc.parents) {
                if (!(parent instanceof TypeDescriptor parentDesc) || !parentDesc.isSealed) {
                    continue;
                }
                AstNode errSite = sub.ctx;
                if (!Objects.equals(parentDesc.declaringModuleKey, subDesc.declaringModuleKey)) {
                    String verb = sub.isInterface() ? "extend" : "implement";
                    recordError(
                            analysis,
                            src,
                            "Cannot "
                                    + verb
                                    + " sealed interface "
                                    + parentDesc.name
                                    + " outside its declaring module",
                            errSite);
                    continue;
                }
                if (sub.isInterface() && !subDesc.isSealed) {
                    recordError(
                            analysis,
                            src,
                            "Interface "
                                    + subDesc.name
                                    + " extending sealed interface "
                                    + parentDesc.name
                                    + " must also be sealed",
                            errSite);
                    continue;
                }
                if (parentDesc.fileScope && isAnonOrLocal) {
                    recordError(
                            analysis,
                            src,
                            "Local or anonymous type cannot implement top-level sealed interface "
                                    + parentDesc.name,
                            errSite);
                    continue;
                }
                if (Boolean.TRUE.equals(exportedTypes.get(parentDesc))
                        && !Boolean.TRUE.equals(exportedTypes.get(subDesc))) {
                    recordError(
                            analysis,
                            src,
                            "Exported sealed interface "
                                    + parentDesc.name
                                    + " exposes non-exported subtype "
                                    + subDesc.name
                                    + ": export "
                                    + subDesc.name,
                            errSite);
                    continue;
                }
                if (!parentDesc.permittedSubtypes.contains(subDesc)) {
                    parentDesc.permittedSubtypes.add(subDesc);
                }
            }
        }
    }

    private static boolean isAnonymousType(BlockScopes pass, TypeNode node) {
        if (node.ctx == null) {
            return true;
        }
        AstNode p = pass.analysis.parent(node.ctx);
        return !(p instanceof AstExpr.Def def && ScopeAnalysis.isDefValue(def, node.ctx));
    }

    private static void recordError(
            ScopeAnalysis analysis, String src, String message, AstNode at) {
        SourceSpan span = at != null ? AstSpans.of(src, at) : SourceSpan.lineOnly(src, 1);
        analysis.recordError(
                DiagnosticHints.spanDiagnostic(
                        message, span, org.babblelang.diagnostics.Severity.ERROR, src));
    }
}
