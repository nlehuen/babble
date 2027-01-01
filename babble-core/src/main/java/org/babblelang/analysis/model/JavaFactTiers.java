package org.babblelang.analysis.model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * How Babble knows each fact of one Java call contract ({@code BIP054-D4}). A fact that is absent
 * is one the contract does not state, so the top contract holds for it.
 *
 * <p>Tiers never change what a contract says, only how it is explained. They are computed on first
 * use, because proving a fact without any axiom costs a bytecode analysis of its own.
 */
public final class JavaFactTiers {
    /** How a fact is known. */
    public enum Tier {
        /** Babble established it on the code that runs. */
        VERIFIED,
        /** An axiom, annotation or host asserts it, or its proof rests on such an assertion. */
        TRUSTED
    }

    /** The tiers of a contract that states no fact. */
    public static final JavaFactTiers NONE = new JavaFactTiers(Map::of);

    private final Supplier<Map<JavaFact, Tier>> source;
    private volatile Map<JavaFact, Tier> tiers;

    public JavaFactTiers(Supplier<Map<JavaFact, Tier>> source) {
        this.source = source;
    }

    /** The tier of every stated fact, in {@link JavaFact} order. */
    public Map<JavaFact, Tier> tiers() {
        Map<JavaFact, Tier> known = tiers;
        if (known == null) {
            Map<JavaFact, Tier> computed = new EnumMap<>(JavaFact.class);
            computed.putAll(source.get());
            known = Collections.unmodifiableMap(computed);
            tiers = known;
        }
        return known;
    }

    /** The stated facts of {@code tier}, in {@link JavaFact} order. */
    public Set<JavaFact> factsOf(Tier tier) {
        Set<JavaFact> out = EnumSet.noneOf(JavaFact.class);
        tiers().forEach((fact, known) -> {
            if (known == tier) {
                out.add(fact);
            }
        });
        return out;
    }
}
