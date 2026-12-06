package org.babblelang.engine.impl;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import org.antlr.v4.runtime.ParserRuleContext;
import org.babblelang.analysis.AstSpans;
import org.babblelang.analysis.ScopeAnalysis;
import org.babblelang.common.BabbleFrame;
import org.babblelang.common.SourceSpan;
import org.babblelang.parser.BabbleParser;
import org.babblelang.runtime.jvm.BabbleClass;
import org.babblelang.runtime.jvm.InterpretedInstance;

/**
 * Lightweight per-thread call-frame stack for the tree-walking {@link Interpreter} ({@code
 * BIP062-D6}).
 *
 * <p>Pushed/popped on module evaluation, {@link Function#invoke} (outside the {@code BIP024} self
 * tail-call loop so self tail calls occupy a single frame), and {@code constructAt}. Snapshots the
 * innermost failing {@link SourceSpan} and full cross-module {@link BabbleFrame} list before
 * unwinding.
 */
final class InterpreterFrames {
    private static final class Entry {
        final Interpreter interpreter;
        final String symbol;
        int callLine;

        Entry(Interpreter interpreter, String symbol) {
            this.interpreter = interpreter;
            this.symbol = symbol;
        }
    }

    record FailureSnapshot(SourceSpan span, List<BabbleFrame> frames) {}

    private static final ThreadLocal<InterpreterFrames> CURRENT = new ThreadLocal<>();

    private final Deque<Entry> stack = new ArrayDeque<>();
    private Throwable capturedThrowable;
    private FailureSnapshot capturedSnapshot;

    private static InterpreterFrames getOrCreate() {
        InterpreterFrames frames = CURRENT.get();
        if (frames == null) {
            frames = new InterpreterFrames();
            CURRENT.set(frames);
        }
        return frames;
    }

    static Object inFrame(
            Interpreter interpreter, String symbol, java.util.function.Supplier<Object> body) {
        push(interpreter, symbol);
        try {
            return body.get();
        } catch (Throwable t) {
            recordFailure(t);
            throw t;
        } finally {
            pop();
        }
    }

    static void push(Interpreter interpreter, String symbol) {
        InterpreterFrames frames = getOrCreate();
        Entry caller = frames.stack.peek();
        if (caller != null) {
            caller.callLine = lineOf(caller.interpreter.getLast());
        }
        frames.stack.push(new Entry(interpreter, symbol));
    }

    static void pop() {
        InterpreterFrames frames = CURRENT.get();
        if (frames == null) {
            return;
        }
        if (!frames.stack.isEmpty()) {
            frames.stack.pop();
        }
        if (frames.stack.isEmpty()) {
            frames.capturedThrowable = null;
            frames.capturedSnapshot = null;
            CURRENT.remove();
        }
    }

    /** Records the innermost failure snapshot if {@code t} has not been captured yet. */
    static void recordFailure(Throwable t) {
        InterpreterFrames frames = CURRENT.get();
        if (frames == null || frames.stack.isEmpty() || frames.capturedThrowable == t) {
            return;
        }
        frames.capturedThrowable = t;
        frames.capturedSnapshot = frames.snapshot();
    }

    /** Consumes any captured snapshot for {@code t}, or snapshots the current top-level frame. */
    static FailureSnapshot consumeFailure(Throwable t, Interpreter fallback) {
        InterpreterFrames frames = CURRENT.get();
        if (frames != null) {
            if (frames.capturedThrowable == t && frames.capturedSnapshot != null) {
                FailureSnapshot snap = frames.capturedSnapshot;
                frames.capturedThrowable = null;
                frames.capturedSnapshot = null;
                return snap;
            }
            if (!frames.stack.isEmpty()) {
                return frames.snapshot();
            }
        }
        SourceSpan sp = AstSpans.of(fallback.sourceName, fallback.getLast());
        return new FailureSnapshot(
                sp, List.of(new BabbleFrame(fallback.sourceName, "<module>", sp.line(), false)));
    }

    private FailureSnapshot snapshot() {
        List<BabbleFrame> out = new ArrayList<>(stack.size());
        SourceSpan innermost = SourceSpan.UNKNOWN;
        boolean first = true;
        for (Entry e : stack) {
            String mod = e.interpreter.sourceName;
            int line;
            if (first) {
                first = false;
                innermost = AstSpans.of(mod, e.interpreter.getLast());
                line = innermost.line();
            } else {
                line = e.callLine > 0 ? e.callLine : lineOf(e.interpreter.getLast());
            }
            out.add(new BabbleFrame(mod, e.symbol, line, false));
        }
        return new FailureSnapshot(innermost, List.copyOf(out));
    }

    static String symbolFor(
            BabbleParser.FunctionLiteralContext def, Object thiz, String moduleName) {
        String name = ScopeAnalysis.functionName(def);
        if (thiz instanceof InterpretedInstance inst) {
            String owner = inst.babbleClass().shape().name();
            return name != null ? owner + "." + name : owner + ".<fn>";
        }
        if (thiz instanceof BabbleClass cls) {
            String owner = cls.shape().name();
            return name != null ? owner + "." + name : owner + ".<fn>";
        }
        if (name != null) {
            return name;
        }
        String enclosing = enclosingSymbolName(def);
        if (enclosing != null) {
            return enclosing + ".<fn>";
        }
        int line = def.getStart() != null ? def.getStart().getLine() : 0;
        return line > 0 ? "<fn at " + moduleName + ":" + line + ">" : "<fn>";
    }

    private static String enclosingSymbolName(ParserRuleContext ctx) {
        for (ParserRuleContext cur = ctx.getParent(); cur != null; cur = cur.getParent()) {
            if (cur instanceof BabbleParser.FunctionLiteralContext fn) {
                String n = ScopeAnalysis.functionName(fn);
                if (n != null) {
                    return n;
                }
            }
        }
        return null;
    }

    private static int lineOf(ParserRuleContext ctx) {
        return ctx != null && ctx.getStart() != null ? ctx.getStart().getLine() : 0;
    }
}
