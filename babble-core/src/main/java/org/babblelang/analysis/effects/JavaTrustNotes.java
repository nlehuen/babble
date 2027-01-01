package org.babblelang.analysis.effects;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.babblelang.analysis.model.JavaFact;
import org.babblelang.analysis.model.JavaFactTiers.Tier;
import org.babblelang.analysis.typed.TypedExpr;
import org.babblelang.analysis.typed.TypedTreeWalk;

/**
 * {@code note:} lines for diagnostics that hold only because Babble trusts a fact about Java it did
 * not verify ({@code BIP054-D4}). Only runs once a diagnostic is being reported, since labelling a
 * fact costs a bytecode analysis.
 */
final class JavaTrustNotes {
    /** What makes dropping a call that nobody uses the result of safe. */
    static final Set<JavaFact> NO_SIDE_EFFECT =
            EnumSet.of(
                    JavaFact.NO_IO,
                    JavaFact.NOTHROW,
                    JavaFact.TERMINATING,
                    JavaFact.RECEIVER_UNCHANGED,
                    JavaFact.ARGUMENTS_UNCHANGED);

    private JavaTrustNotes() {}

    /** The note for an axiom that a Babble class must obey, whatever class implements it. */
    static String contract(String axiomLabel) {
        return axiomLabel
                + " is trusted, not verified: callers rely on it for every implementation";
    }

    /** One note per Java callee in {@code expr} that is trusted for any of {@code needed}. */
    static List<String> callsIn(EffectChecker ec, TypedExpr expr, Set<JavaFact> needed) {
        Set<String> notes = new LinkedHashSet<>();
        Deque<TypedExpr> work = new ArrayDeque<>();
        if (expr != null) {
            work.add(expr);
        }
        while (!work.isEmpty()) {
            TypedExpr e = work.poll();
            if (e instanceof TypedExpr.Lambda) {
                continue; // creating a closure runs none of its calls
            }
            if (e instanceof TypedExpr.CallJava call && call.member() != null) {
                addNote(ec, call.member(), needed, notes);
            }
            TypedTreeWalk.forEachChild(e, work::add);
        }
        return List.copyOf(notes);
    }

    private static void addNote(
            EffectChecker ec,
            TypedExpr.JavaMemberRef member,
            Set<JavaFact> needed,
            Set<String> notes) {
        String facts =
                CalleeEffectResolver.javaProfileOf(ec, member)
                        .facts()
                        .factsOf(Tier.TRUSTED)
                        .stream()
                        .filter(needed::contains)
                        .map(JavaFact::label)
                        .collect(Collectors.joining(", "));
        if (!facts.isEmpty()) {
            String name = member.isConstructor() ? "new" : member.name();
            notes.add(
                    member.owner().getName() + "." + name + " is trusted, not verified: " + facts);
        }
    }
}
