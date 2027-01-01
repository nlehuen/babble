package org.babblelang.analysis;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.babblelang.analysis.model.VariableKind;
import org.babblelang.ast.AstNode;

/**
 * Static lexical name resolution ({@code BIP015-D6}): the variable each name refers to, how each
 * scope is represented, and what each method captures.
 */
public final class Resolution {
    /** A variable of a frame scope. */
    public static final class Variable {
        private final String name;
        private final VariableKind kind;
        private final AstNode method;
        private final AstNode declaration;
        private boolean cell;
        private boolean capturedByValue;
        private boolean kept;
        private boolean used;

        Variable(String name, VariableKind kind, AstNode method, AstNode declaration) {
            this.name = name;
            this.kind = kind;
            this.method = method;
            this.declaration = declaration;
        }

        /** The def or parameter declaration, or null for this and recurse. */
        public AstNode declaration() {
            return declaration;
        }

        public String name() {
            return name;
        }

        public VariableKind kind() {
            return kind;
        }

        /**
         * The function literal, class/record expression, or file whose method holds the variable.
         */
        public AstNode method() {
            return method;
        }

        public boolean isCell() {
            return cell;
        }

        public boolean isCapturedByValue() {
            return capturedByValue;
        }

        public boolean isCaptured() {
            return cell || capturedByValue;
        }

        public boolean isUsed() {
            return used;
        }

        public boolean mayBeUndefined() {
            return kind == VariableKind.DEFINITION || (kind == VariableKind.PARAMETER && cell);
        }

        void markCell() {
            cell = true;
            capturedByValue = false;
        }

        void markCapturedByValue() {
            if (!cell) {
                capturedByValue = true;
            }
        }

        /** Whether a method of a class names this parameter of its primary constructor. */
        public boolean isKept() {
            return kept;
        }

        void markKept() {
            kept = true;
        }

        void markUsed() {
            used = true;
        }

        @Override
        public String toString() {
            return name + (cell ? " (cell)" : capturedByValue ? " (value)" : "");
        }
    }

    final Map<AstNode, Variable> bindings = new IdentityHashMap<>();
    final Map<AstNode, List<Variable>> declared = new IdentityHashMap<>();
    final Map<AstNode, LinkedHashSet<Variable>> captured = new IdentityHashMap<>();
    final Set<AstNode> namespaceScopes = Collections.newSetFromMap(new IdentityHashMap<>());

    Resolution() {}

    /** The variable a name occurrence refers to, or null when resolved dynamically. */
    public Variable variable(AstNode occurrence) {
        return bindings.get(occurrence);
    }

    /** The variables a frame scope declares, to create when it is entered. */
    public List<Variable> declared(AstNode scopeOwner) {
        return declared.getOrDefault(scopeOwner, List.of());
    }

    /** Whether a scope keeps a runtime namespace rather than JVM locals. */
    public boolean isNamespaceScope(AstNode scopeOwner) {
        return namespaceScopes.contains(scopeOwner);
    }

    /** The variables of enclosing methods that {@code method} captures, in fixed order. */
    public List<Variable> captured(AstNode method) {
        LinkedHashSet<Variable> variables = captured.get(method);
        return variables == null ? List.of() : List.copyOf(variables);
    }
}
