package org.babblelang.analysis;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.parser.BabbleParser;

/**
 * Per-walk transient state of {@link TypeChecker} ({@code BIP036-P1}). Instantiating a fresh {@code
 * TypingPass} replaces {@code TypeChecker.resetPass()} so no walk-scoped map or flag can leak
 * between convergence and verification walks.
 */
final class TypingPass {
    final TypingResults output = new TypingResults();
    final Set<ParserRuleContext> inProgress = new HashSet<>();
    final Set<BabbleParser.FunctionLiteralContext> functions = new LinkedHashSet<>();
    final Deque<TypeChecker.LoopContext> loopStack = new ArrayDeque<>();
    final Map<BabbleParser.FunctionLiteralContext, Type> contextualReturnTypes =
            new IdentityHashMap<>();
    final Map<BabbleParser.FunctionLiteralContext, List<Type.TypeVar>> contextualTypeParams =
            new IdentityHashMap<>();
    final Set<ParserRuleContext> nextEscapingTargets =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<ParserRuleContext> p7Params = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<ParserRuleContext> failedDefs = Collections.newSetFromMap(new IdentityHashMap<>());
    final Set<BabbleParser.FunctionLiteralContext> silentRecursiveResults =
            Collections.newSetFromMap(new IdentityHashMap<>());
    final List<String> contextMismatches = new ArrayList<>();
    final Map<ParserRuleContext, Type> literalContexts = new IdentityHashMap<>();
    final Map<BabbleParser.AxiomExpressionContext, Type> babbleAxiomTypes = new IdentityHashMap<>();
    TypeEnv env = TypeEnv.EMPTY;
}
